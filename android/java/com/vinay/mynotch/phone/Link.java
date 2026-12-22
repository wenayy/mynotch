package com.vinay.mynotch.phone;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The connection to the Mac. One thread keeps a request parked there so commands arrive instantly;
 * another sends events as they happen. The Mac's IP changes with the hotspot, so any failure looks
 * the current one up again.
 */
final class Link {
    interface Host {
        JSONObject snapshot() throws JSONException;       // {notes:[…], call:{…}?, icons:{…}}
        void command(JSONObject c) throws JSONException;
    }

    enum Status { NOT_PAIRED, CONNECTING, CONNECTED, REJECTED }

    static volatile Status status = Status.NOT_PAIRED;
    static volatile String macName = "";

    private final Context ctx;
    private final Host host;
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final Object wake = new Object();
    private volatile boolean running = true, dirty = true, nudged;
    private final AtomicReference<HttpURLConnection> parked = new AtomicReference<>();
    private final Thread poller = new Thread(this::pollLoop, "mynotch-poll");

    Link(Context ctx, Host host) { this.ctx = ctx.getApplicationContext(); this.host = host; }

    void start() { poller.start(); }

    void stop() {
        running = false;
        sender.shutdown();
        poller.interrupt();
        resync();
    }

    /** Skip any waiting and reconnect with a full snapshot. */
    void resync() {
        dirty = true;
        HttpURLConnection c = parked.get();
        if (c != null) c.disconnect();
        nudge();
    }

    private void nudge() { synchronized (wake) { nudged = true; wake.notifyAll(); } }

    void send(JSONObject event) {
        if (!running) return;
        PowerManager.WakeLock lock = ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mynotch:event");
        lock.acquire(15000);
        sender.execute(() -> {
            try {
                JSONObject m = new JSONObject().put("kind", "event").put("events", new JSONArray().put(event));
                Object icons = event.remove("icons");
                if (icons != null) m.put("icons", icons);
                try { request(m, 6000, null); }
                catch (IOException e) {
                    if (e instanceof Wire.Rejected || !lookUp(ctx)) throw e;
                    request(m, 6000, null);     // the Mac just moved to a new address
                }
            } catch (Exception e) {
                resync();       // the snapshot carries whatever this event would have said
            } finally {
                if (lock.isHeld()) lock.release();
            }
        });
    }

    private void pollLoop() {
        int failures = 0;
        while (running) {
            try {
                if (Pairing.load(ctx) == null) { status = Status.NOT_PAIRED; pause(3600_000); continue; }
                if (dirty) {
                    dirty = false;
                    try { request(host.snapshot().put("kind", "hello").put("device", deviceName()), 8000, parked); }
                    catch (Exception e) { dirty = true; throw e; }
                }
                request(new JSONObject().put("kind", "poll"), 40_000, parked);
                failures = 0;
            } catch (Wire.Rejected e) {
                status = Status.REJECTED;
                dirty = true;
                pause(60_000);
            } catch (Exception e) {
                if (!running) return;
                if (status == Status.CONNECTED) status = Status.CONNECTING;
                dirty = true;
                boolean moved = lookUp(ctx);
                failures++;
                if (!moved || failures > 1) pause(Math.min(120_000, 2000L << Math.min(failures, 6)));
            }
        }
    }

    private void pause(long ms) {
        synchronized (wake) {
            if (!nudged) try { wake.wait(ms); } catch (InterruptedException ignored) { }
            nudged = false;
        }
    }

    private void request(JSONObject m, int timeout, AtomicReference<HttpURLConnection> slot) throws IOException, GeneralSecurityException, JSONException {
        Pairing p = Pairing.load(ctx);
        if (p == null) throw new IOException("not paired");
        SharedPreferences s = Pairing.prefs(ctx);
        String ip = s.getString("ip", null);
        if (ip == null) {
            if (!lookUp(ctx)) throw new IOException("Mac not found");
            ip = s.getString("ip", null);
        }
        String id = Wire.requestId();
        m.put("n", id).put("t", System.currentTimeMillis());
        Intent b = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b != null) {
            m.put("bat", 100 * b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)));
            m.put("chg", b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
        }
        byte[] plain = m.toString().getBytes(StandardCharsets.UTF_8);
        JSONObject r = new JSONObject(new String(Wire.post(ip, s.getInt("port", 51515), p.key, plain, timeout, slot), StandardCharsets.UTF_8));
        if (!id.equals(r.optString("n"))) throw new GeneralSecurityException("stale answer");
        macName = r.optString("mac", "your Mac");
        status = Status.CONNECTED;
        JSONArray cmds = r.optJSONArray("cmds");
        for (int i = 0; cmds != null && i < cmds.length(); i++) run(cmds.getJSONObject(i));
    }

    private void run(JSONObject c) throws JSONException {
        switch (c.optString("c")) {
            case "hello": dirty = true; break;
            case "off":
                Set<String> off = new HashSet<>();
                JSONArray a = c.getJSONArray("pkgs");
                for (int i = 0; i < a.length(); i++) off.add(a.getString(i));
                Pairing.setOff(ctx, off);
                break;
            default: host.command(c);
        }
    }

    /** Asks the Worker for the Mac's current address. True if it changed. */
    static boolean lookUp(Context ctx) {
        Pairing p = Pairing.load(ctx);
        if (p == null) return false;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(Pairing.BASE + "/a/" + p.id).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            JSONObject o = new JSONObject(new String(Wire.readAll(c.getInputStream(), 4096), StandardCharsets.UTF_8));
            String ip = o.getString("ip");
            int port = o.getInt("port");
            if (!ip.matches("[0-9.]{7,15}")) return false;
            SharedPreferences s = Pairing.prefs(ctx);
            boolean changed = !ip.equals(s.getString("ip", "")) || port != s.getInt("port", 0);
            s.edit().putString("ip", ip).putInt("port", port).apply();
            return changed;
        } catch (Exception e) { return false; }
    }

    private String deviceName() {
        String n = Settings.Global.getString(ctx.getContentResolver(), Settings.Global.DEVICE_NAME);
        return n != null && !n.isEmpty() ? n : Build.MODEL;
    }
}
