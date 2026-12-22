package com.vinay.mynotch.phone;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import java.io.IOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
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
        boolean urgent();                                  // a call is ringing: keep trying, fast
        void connected();                                  // the Mac has everything again
    }

    enum Status { NOT_PAIRED, CONNECTING, CONNECTED, REJECTED }

    static volatile Status status = Status.NOT_PAIRED;
    static volatile String macName = "";

    private final Context ctx;
    private final Host host;
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final Object wake = new Object();
    private final List<JSONObject> queue = new ArrayList<>();
    private volatile boolean running = true, dirty = true, nudged, paused;
    private volatile boolean reached;       // an event just got through: the address is good, park again at once
    private volatile int seq;               // events so far, to notice one that raced a snapshot
    private volatile long lastKick, heard, probed;     // elapsedRealtime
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

    /** Something suggests the Mac may be back (screen on, Wi-Fi or hotspot changed): stop waiting. */
    void maybeBack(boolean networkChanged) {
        if (status != Status.CONNECTED || paused) { nudge(); return; }
        // The parked request may be hanging on a network that's gone. Without a question it would take 40 s to notice.
        long now = SystemClock.elapsedRealtime();
        if ((!networkChanged && now - heard < 28_000) || now - probed < 3000) return;
        probed = now;
        try { sender.execute(() -> { try { request(new JSONObject().put("kind", "event"), 5000, null); } catch (Exception e) { lost(); } }); }
        catch (RejectedExecutionException ignored) { }
    }

    private void lost() { if (status == Status.CONNECTED) status = Status.CONNECTING; resync(); }

    /** How long to leave the Mac alone when it isn't there. A failed try costs next to nothing while the phone is in use. */
    private long patience(int failures) {
        if (host.urgent()) return 2000;
        boolean awake = ctx.getSystemService(PowerManager.class).isInteractive();
        long most = awake ? 15_000 : SystemClock.elapsedRealtime() - heard < 3600_000 ? 60_000 : 120_000;
        return Math.min(most, 2000L << Math.min(failures, 6));
    }

    private PowerManager.WakeLock stayAwake(long ms) {
        PowerManager.WakeLock l = ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mynotch:link");
        l.setReferenceCounted(false);
        l.acquire(ms);
        return l;
    }

    /** Events go out in order; whatever piles up during a request leaves together in the next one. */
    void send(JSONObject event) {
        if (!running) return;
        String kind = event.optString("e");
        boolean note = kind.equals("note") || kind.equals("gone");
        if (note || kind.equals("call")) seq++;
        if (note && status != Status.CONNECTED) {
            // Away from the Mac. The snapshot on reconnect carries this, so don't spend battery on every notification.
            dirty = true;
            long now = SystemClock.elapsedRealtime();
            if (now - lastKick > 60_000) { lastKick = now; stayAwake(10_000); nudge(); }
            return;
        }
        synchronized (queue) { queue.add(event); }
        PowerManager.WakeLock lock = stayAwake(20_000);
        try { sender.execute(() -> { try { drain(); } finally { if (lock.isHeld()) lock.release(); } }); }
        catch (RejectedExecutionException e) { lock.release(); }
    }

    private void drain() {
        List<JSONObject> batch;
        synchronized (queue) {
            if (queue.isEmpty()) return;
            batch = new ArrayList<>(queue.subList(0, Math.min(40, queue.size())));
            queue.subList(0, batch.size()).clear();
        }
        try {
            JSONArray events = new JSONArray();
            JSONObject icons = new JSONObject();
            boolean ringing = false;
            for (JSONObject e : batch) {
                Object o = e.remove("icons");
                if (o instanceof JSONObject) for (Iterator<String> i = ((JSONObject) o).keys(); i.hasNext(); ) { String k = i.next(); icons.put(k, ((JSONObject) o).get(k)); }
                ringing |= e.optString("state").equals("ringing");
                events.put(e);
            }
            JSONObject m = new JSONObject().put("kind", "event").put("events", events);
            if (icons.length() > 0) m.put("icons", icons);
            try { request(m, 6000, null); }
            catch (IOException e) {
                if (e instanceof Wire.Rejected || !lookUp(ctx)) throw e;
                request(m, 6000, null);     // the Mac just moved to a new address
            }
            // Answer and Decline come back on the parked request. Make sure there is a live one, right now.
            reached = true;
            if (ringing) { HttpURLConnection c = parked.get(); if (c != null) c.disconnect(); }
            if (ringing || paused) nudge();
        } catch (Exception e) {
            // The snapshot will carry notifications and calls. Everything else has to be said again.
            synchronized (queue) {
                int at = 0;
                for (JSONObject o : batch) if (AGAIN.contains(o.optString("e")) && o.optInt("tries") < 5) try { queue.add(at++, o.put("tries", o.optInt("tries") + 1)); } catch (JSONException ignored) { }
                while (queue.size() > 100) queue.remove(queue.size() - 1);
            }
            lost();
            return;         // after the next hello
        }
        boolean more;
        synchronized (queue) { more = !queue.isEmpty(); }
        if (more && running) drain();
    }

    private static final Set<String> AGAIN = new HashSet<>(java.util.Arrays.asList("got", "sms", "set", "fail", "ringstop"));

    private void pollLoop() {
        int failures = 0;
        while (running) {
            try {
                if (Pairing.load(ctx) == null) { status = Status.NOT_PAIRED; pause(3600_000); continue; }
                if (dirty) {
                    dirty = false;
                    int at = seq;
                    try { request(host.snapshot().put("kind", "hello").put("device", deviceName(ctx)), 8000, parked); }
                    catch (Exception e) { dirty = true; throw e; }
                    failures = 0;
                    synchronized (queue) { if (!queue.isEmpty()) sender.execute(this::drain); }
                    host.connected();
                    if (seq != at) { dirty = true; Thread.sleep(400); continue; }     // something happened meanwhile: the Mac may have it in the wrong order
                }
                request(new JSONObject().put("kind", "poll"), 40_000, parked);
                failures = 0;
                reached = false;
            } catch (Wire.Rejected e) {
                status = Status.REJECTED;
                dirty = true;
                lookUp(ctx);            // or a different Mac now has the old address
                pause(60_000);
            } catch (Exception e) {
                if (!running) return;
                if (reached) { reached = false; continue; }
                if (status == Status.CONNECTED) status = Status.CONNECTING;
                dirty = true;
                boolean moved = lookUp(ctx);
                failures++;
                if ((!moved || failures > 1) && pause(patience(failures))) failures = 0;
            }
        }
    }

    /** True if something cut the wait short. */
    private boolean pause(long ms) {
        synchronized (wake) {
            paused = true;
            if (!nudged) try { wake.wait(ms); } catch (InterruptedException ignored) { }
            paused = false;
            boolean n = nudged;
            nudged = false;
            return n;
        }
    }

    private void request(JSONObject m, int timeout, AtomicReference<HttpURLConnection> slot) throws IOException, GeneralSecurityException, JSONException {
        SharedPreferences s = Pairing.prefs(ctx);
        m.put("ack", s.getLong("ack", 0));
        Intent b = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b != null) {
            m.put("bat", 100 * b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)));
            m.put("chg", b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
        }
        JSONObject r = exchange(ctx, m, timeout, slot);
        String mac = r.optString("mac", "your Mac");
        if (!mac.equals(macName)) { macName = mac; s.edit().putString("macName", mac).apply(); }
        status = Status.CONNECTED;
        heard = SystemClock.elapsedRealtime();
        JSONArray cmds = r.optJSONArray("cmds");
        synchronized (this) {
            for (int i = 0; cmds != null && i < cmds.length(); i++) {
                JSONObject c = cmds.getJSONObject(i);
                long q = c.optLong("q");                          // the Mac repeats a command until we confirm its number
                if (q > 0) {
                    if (q <= s.getLong("ack", 0)) continue;
                    s.edit().putLong("ack", q).apply();
                }
                try { run(c); } catch (JSONException | RuntimeException ignored) { }      // one bad command must not cut the link
            }
        }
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

    // MARK: Talking to the Mac, whoever asks

    /** Wi-Fi without internet, or a VPN: Android then sends everything another way, where the Mac isn't. */
    private static URLConnection route(Context c, URL u) throws IOException {
        ConnectivityManager m = c.getSystemService(ConnectivityManager.class);
        InetAddress mac = InetAddress.getByName(u.getHost());
        Network usual = m.getActiveNetwork();
        for (Network n : m.getAllNetworks()) {
            NetworkCapabilities k = m.getNetworkCapabilities(n);
            LinkProperties l = m.getLinkProperties(n);
            if (n.equals(usual) || k == null || l == null || !k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || k.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            for (RouteInfo r : l.getRoutes()) if (!r.isDefaultRoute() && r.matches(mac)) return n.openConnection(u);
        }
        return u.openConnection();
    }

    /** The Mac's clock minus ours. It turns away messages from long ago (recordings), so go by its time. */
    private static volatile long ahead;

    static long now() { return System.currentTimeMillis() + ahead; }

    /** True if the Mac wants the message again, with the right time. */
    static boolean late(JSONObject answer) {
        long diff = answer.optLong("t") - System.currentTimeMillis();
        boolean late = answer.optBoolean("late");
        if (answer.has("t") && (late || Math.abs(diff - ahead) > 2000)) ahead = diff;
        return late;
    }

    /** Address to try, from last time or from the Worker. */
    static String ip(Context c) throws IOException {
        SharedPreferences s = Pairing.prefs(c);
        if (s.getString("ip", null) == null) lookUp(c);
        String ip = s.getString("ip", null);
        if (ip == null) throw new ConnectException("Mac not found");
        return ip;
    }
    static int port(Context c) { return Pairing.prefs(c).getInt("port", 51515); }

    /** One sealed message and the Mac's answer. */
    static JSONObject exchange(Context c, JSONObject m, int timeout, AtomicReference<HttpURLConnection> slot) throws IOException, GeneralSecurityException, JSONException {
        Pairing p = agreed(c);
        for (int tries = 1; ; tries++) {
            String id = Wire.requestId();
            m.put("n", id).put("t", now()).put("dev", Pairing.device(c));
            JSONObject r;
            try { r = parse(Wire.post(ip(c), port(c), p.keys(), Wire.utf(m.toString()), timeout, slot), id); }
            catch (Wire.Rejected e) {
                if (tries > 1 || p.code == null) throw e;
                p = agree(c, p);          // it never heard the key we made
                continue;
            }
            if (!late(r)) { Pairing.settled(c); return r; }
            if (tries > 2) throw new IOException("clocks disagree");
        }
    }

    static JSONObject parse(byte[] answer, String id) throws GeneralSecurityException, JSONException {
        JSONObject r = new JSONObject(new String(answer, StandardCharsets.UTF_8));
        if (!id.equals(r.optString("n"))) throw new GeneralSecurityException("stale answer");
        return r;
    }

    static Pairing agreed(Context c) throws IOException, GeneralSecurityException, JSONException {
        Context app = c.getApplicationContext();
        Wire.opener = u -> route(app, u);
        Pairing p = Pairing.load(c);
        if (p == null) throw new IOException("not paired");
        return p.agreed != null ? p : agree(c, p);
    }

    /** Turns the scanned code into a key only this phone and that Mac know. */
    private static synchronized Pairing agree(Context c, Pairing was) throws IOException, GeneralSecurityException, JSONException {
        Pairing p = Pairing.load(c);
        if (p == null) throw new IOException("not paired");
        if (p.agreed != null && !java.util.Arrays.equals(p.agreed, was.agreed)) return p;       // another thread just did
        Wire.Handshake h = new Wire.Handshake();
        Wire.Keys code = new Wire.Keys(p.code);
        for (int tries = 1; ; tries++) {
            String id = Wire.requestId();
            JSONObject m = new JSONObject().put("n", id).put("t", now()).put("dev", Pairing.device(c)).put("kind", "pair").put("device", deviceName(c))
                    .put("pub", Base64.encodeToString(h.pub, Base64.NO_WRAP));
            JSONObject r = parse(Wire.post(ip(c), port(c), code, Wire.utf(m.toString()), 8000, null), id);
            if (late(r) && tries < 3) continue;
            byte[] root = h.finish(Base64.decode(r.getString("pub"), Base64.DEFAULT), p.code);
            Pairing now = Pairing.load(c);
            if (now == null || !java.util.Arrays.equals(now.code, p.code)) throw new IOException("scanned another code meanwhile");
            Pairing.agree(c, root);
            return Pairing.load(c);
        }
    }

    private static final Pattern LOCAL = Pattern.compile("(10\\.\\d{1,3}|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\.\\d{1,3}\\.\\d{1,3}");

    /** Asks the Worker for the Mac's current address. True if it changed. */
    static boolean lookUp(Context ctx) {
        Pairing p = Pairing.load(ctx);
        if (p == null) return false;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(Pairing.BASE + "/a/" + p.id).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setUseCaches(false);
            JSONObject o = new JSONObject(new String(Wire.readAll(c.getInputStream(), 4096), StandardCharsets.UTF_8));
            String ip = o.getString("ip");
            int port = o.getInt("port");
            if (!LOCAL.matcher(ip).matches()) return false;       // whatever happens to the Worker, nothing leaves the local network
            SharedPreferences s = Pairing.prefs(ctx);
            boolean changed = !ip.equals(s.getString("ip", "")) || port != s.getInt("port", 0);
            s.edit().putString("ip", ip).putInt("port", port).apply();
            return changed;
        } catch (Exception e) { return false; }
    }

    private static String deviceName(Context c) {
        String n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        return n != null && !n.isEmpty() ? n : Build.MODEL;
    }
}
