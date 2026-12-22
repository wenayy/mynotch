package com.vinay.mynotch.phone;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads notifications (Do Not Disturb hides them from you, not from here) and acts on them for the Mac. */
public final class NoteService extends NotificationListenerService implements Link.Host {
    static volatile NoteService live;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, String> sent = new HashMap<>();     // key → last content, so silent refreshes aren't re-sent
    private final Set<String> iconsSent = new HashSet<>();
    private Link link;
    Calls calls;
    private Inbox inbox;
    Finder finder;
    private Shots shots;
    private final BroadcastReceiver moments = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (link != null) link.maybeBack(!Intent.ACTION_SCREEN_ON.equals(i.getAction())); }
    };

    @Override public void onListenerConnected() {
        if (link != null) return;
        calls = new Calls(this, this::showing, e -> { if (link != null) link.send(e); });
        inbox = new Inbox(this, e -> { Link l = link; if (l != null) l.send(e); });
        finder = new Finder(this, () -> tell("ringstop", 0));
        // Good moments to look for the Mac again.
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction("android.net.conn.CONNECTIVITY_CHANGE");
        f.addAction("android.net.wifi.WIFI_AP_STATE_CHANGED");
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(moments, f, RECEIVER_EXPORTED); else registerReceiver(moments, f);
        link = new Link(this, this);
        shots = new Shots(this);
        shots.update();
        live = this;
        link.start();
    }

    @Override public void onListenerDisconnected() {
        shutDown();
        requestRebind(new ComponentName(this, NoteService.class));
    }

    @Override public void onDestroy() { shutDown(); super.onDestroy(); }

    private void shutDown() {
        if (live == this) live = null;
        if (link != null) { link.stop(); unregisterReceiver(moments); finder.stop(); shots.stop(); }
        link = null;
    }

    static void resync() { NoteService s = live; if (s != null && s.link != null) s.link.resync(); }

    // For the app's screens, whether or not Android is running this service right now.

    static void emit(JSONObject e) { NoteService s = live; if (s != null && s.link != null) s.link.send(e); }
    static JSONObject call() { NoteService s = live; try { return s == null || s.calls == null ? null : s.calls.current(); } catch (JSONException e) { return null; } }
    static void settings() { NoteService s = live; if (s != null && s.shots != null) s.shots.update(); }
    static boolean fetch(String id, String name, long size) { NoteService s = live; if (s == null || s.inbox == null) return false; s.inbox.again(id, name, size); return true; }

    // MARK: phone → Mac

    @Override public void onNotificationPosted(StatusBarNotification n, RankingMap ranking) {
        if (link == null) return;
        try {
            if (Calls.isCall(n.getNotification())) { calls.posted(n); return; }
            JSONObject o = describe(n, ranking);
            if (o == null) return;
            String content = content(n, o);
            synchronized (sent) { if (content.equals(sent.put(n.getKey(), content))) return; }
            JSONObject icons = new JSONObject();
            addIcon(n.getPackageName(), icons);
            if (icons.length() > 0) o.put("icons", icons);
            link.send(o.put("e", "note"));
        } catch (JSONException | RuntimeException ignored) { }      // another app's odd notification must not stop the rest
    }

    /** What has to change for a repeat post to count as news. The time catches someone sending "ok" twice. */
    private static String content(StatusBarNotification s, JSONObject o) throws JSONException {
        Parcelable[] m = s.getNotification().extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        long at = m != null && m.length > 0 && m[m.length - 1] instanceof Bundle ? ((Bundle) m[m.length - 1]).getLong("time") : 0;
        // The words themselves too: two hidden codes in a row look the same from outside.
        return at + "\n" + o.getString("title") + "\n" + o.getString("text") + "\n" + text(s.getNotification().extras, Notification.EXTRA_TEXT);
    }

    private StatusBarNotification[] showing() { try { return getActiveNotifications(); } catch (RuntimeException e) { return null; } }

    private void tell(String what, long q) {
        try { if (link != null) link.send(new JSONObject().put("e", what).put("q", q)); } catch (JSONException ignored) { }
    }

    @Override public void onNotificationRemoved(StatusBarNotification n) {
        if (link == null) return;
        try { if (Calls.isCall(n.getNotification())) { calls.removed(n); return; } } catch (RuntimeException e) { return; }
        synchronized (sent) { if (sent.remove(n.getKey()) == null) return; }
        try { link.send(new JSONObject().put("e", "gone").put("key", n.getKey())); } catch (JSONException ignored) { }
    }

    @Override public boolean urgent() { return calls.ringing(); }
    @Override public void connected() { if (shots != null) shots.catchUp(); }

    /** Android sometimes drops a listener for good, for instance after an update, while the permission stays on.
     *  Any change to one of our components makes it look again, so flip one that does nothing.
     *  Never the service itself: switching that off would take the permission away. */
    static void revive(Context c) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (live != null || !Permissions.notes(c) || now - revived < 60_000) return;
        revived = now;
        PackageManager pm = c.getPackageManager();
        ComponentName spare = new ComponentName(c, Spare.class);
        boolean on = pm.getComponentEnabledSetting(spare) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        try { pm.setComponentEnabledSetting(spare, on ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED : PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP); }
        catch (RuntimeException ignored) { }
    }
    private static long revived = -60_000;

    public static final class Spare extends BroadcastReceiver { @Override public void onReceive(Context c, Intent i) { } }

    @Override public JSONObject snapshot() throws JSONException {
        JSONArray notes = new JSONArray();
        StatusBarNotification[] all = getActiveNotifications();
        RankingMap ranking = getCurrentRanking();
        Map<String, String> now = new HashMap<>();
        if (all != null) for (StatusBarNotification n : all) {
            if (Calls.isCall(n.getNotification())) continue;
            JSONObject o;
            try { o = describe(n, ranking); } catch (RuntimeException e) { continue; }
            if (o == null || notes.length() >= 60) continue;
            notes.put(o);
            now.put(n.getKey(), content(n, o));
        }
        synchronized (sent) { sent.clear(); sent.putAll(now); }
        JSONObject m = new JSONObject().put("notes", notes)        // the Mac asks for icons it lacks
                .put("caps", new JSONObject().put("sms", Sms.allowed(this)).put("contacts", Sms.contacts(this)));
        JSONObject call = calls.current();
        return call == null ? m : m.put("call", call);
    }

    /** Null for things nobody wants mirrored: ongoing jobs, media players, group headers, silenced apps. */
    private JSONObject describe(StatusBarNotification s, RankingMap ranking) throws JSONException {
        Notification n = s.getNotification();
        String pkg = s.getPackageName();
        if (pkg.equals(getPackageName()) || Pairing.off(this).contains(pkg)) return null;
        if (s.isOngoing() || (n.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_FOREGROUND_SERVICE)) != 0) return null;
        String cat = n.category == null ? "" : n.category;
        if (cat.equals(Notification.CATEGORY_TRANSPORT) || cat.equals(Notification.CATEGORY_PROGRESS)
                || cat.equals(Notification.CATEGORY_SERVICE) || cat.equals(Notification.CATEGORY_SYSTEM)) return null;

        Bundle x = n.extras;
        String title = text(x, Notification.EXTRA_CONVERSATION_TITLE);
        String sender = text(x, Notification.EXTRA_TITLE);
        String body = text(x, Notification.EXTRA_TEXT);
        if (body.isEmpty()) body = text(x, Notification.EXTRA_BIG_TEXT);
        if (title.isEmpty()) title = sender;
        else if (!sender.isEmpty() && !sender.equals(title) && !sender.startsWith(title)) body = sender + ": " + body;
        if (title.isEmpty() && body.isEmpty()) return null;

        int importance = 3;
        Ranking r = new Ranking();
        if (ranking != null && ranking.getRanking(s.getKey(), r)) importance = r.getImportance();
        boolean personal = cat.equals(Notification.CATEGORY_MESSAGE) || cat.equals("missed_call") || cat.equals(Notification.CATEGORY_ALARM)
                || cat.equals(Notification.CATEGORY_REMINDER) || cat.equals(Notification.CATEGORY_EVENT)
                || x.containsKey(Notification.EXTRA_MESSAGES);

        JSONArray actions = new JSONArray();
        for (int i = 0; n.actions != null && i < n.actions.length; i++) {
            Notification.Action a = n.actions[i];
            if (a == null || a.title == null || a.actionIntent == null) continue;
            actions.put(new JSONObject().put("i", i).put("title", clip(a.title.toString(), 40)).put("reply", replyInput(a) != null));
        }
        if (Prefs.on(this, "hideCodes", true)) {
            StringBuilder labels = new StringBuilder();         // "Copy 123456"
            for (int i = 0; i < actions.length(); i++) labels.append('\n').append(actions.getJSONObject(i).getString("title"));
            String around = text(x, Notification.EXTRA_BIG_TEXT) + "\n" + sender + "\n" + text(x, Notification.EXTRA_SUB_TEXT) + "\n" + text(x, Notification.EXTRA_SUMMARY_TEXT);
            if (Codes.in(body, title + "\n" + around + labels) || Codes.in(title + "\n" + body + labels, around)) {
                if (Codes.in(title, body + "\n" + around)) title = appName(this, pkg);
                body = "Code hidden. It's on your phone.";
                actions = new JSONArray();
            }
        }
        return new JSONObject().put("key", s.getKey()).put("pkg", pkg).put("app", appName(this, pkg))
                .put("title", clip(title, 200)).put("text", clip(body, 2000)).put("time", s.getPostTime())
                .put("important", personal && importance >= 3 /* DEFAULT: makes a sound */).put("actions", actions);
    }

    private static String text(Bundle x, String key) {
        CharSequence c = x.getCharSequence(key);
        return c == null ? "" : c.toString().trim();
    }

    private static String clip(String s, int max) { return s.length() <= max ? s : s.substring(0, max); }

    static String appName(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try { return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(); }
        catch (PackageManager.NameNotFoundException e) { return pkg; }
    }

    private void addIcon(String pkg, JSONObject into) throws JSONException {
        synchronized (iconsSent) { if (!iconsSent.add(pkg)) return; }
        try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            Bitmap b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, 96, 96);
            d.draw(new Canvas(b));
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
            into.put(pkg, Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP));
        } catch (PackageManager.NameNotFoundException ignored) { }
    }

    // MARK: Mac → phone

    @Override public void command(JSONObject c) { main.post(() -> {
        try { if (execute(c)) return; } catch (Exception ignored) { }
        tell("fail", c.optLong("q"));
    }); }

    /** False if it could not be done, so the Mac can say so. */
    private boolean execute(JSONObject c) throws Exception {
        if (link == null) return false;
        switch (c.getString("c")) {
            case "answer": calls.answer(c.getString("id")); return true;
            case "decline": case "hangup":
                if (c.has("sms") && c.getString("id").equals(calls.id())) Sms.answer(this, c.getString("sms"), calls.person(), calls.name(), c.getString("text"), NoteService::emit);
                calls.end(c.getString("id"));
                return true;
            case "sms": Sms.send(this, c.getString("id"), c.getString("to"), c.getString("text"), NoteService::emit); return true;
            case "contacts": Sms.find(this, c.getString("query"), NoteService::emit); return true;
            case "set": Mac.save(this, c); return true;
            case "findmacstop": Mac.ringing = false; return true;
            case "dismiss": cancelNotification(c.getString("key")); return true;
            case "get": inbox.fetch(c.getString("id"), c.getString("name"), c.getLong("size")); return true;
            case "ring": finder.start(); return true;
            case "ringstop": finder.stop(); return true;
            case "clip":
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("From your Mac", c.getString("text")));
                return true;
            case "icons":
                JSONObject icons = new JSONObject();
                JSONArray pkgs = c.getJSONArray("pkgs");
                synchronized (iconsSent) { for (int i = 0; i < pkgs.length(); i++) iconsSent.remove(pkgs.getString(i)); }
                for (int i = 0; i < pkgs.length(); i++) addIcon(pkgs.getString(i), icons);
                link.send(new JSONObject().put("e", "icons").put("icons", icons));
                return true;
        }
        StatusBarNotification[] found = getActiveNotifications(new String[]{c.getString("key")});
        if (found == null || found.length == 0) return false;
        Notification.Action a = found[0].getNotification().actions[c.getInt("i")];
        // The phone would ask for your PIN before doing this one. So do we.
        if (android.os.Build.VERSION.SDK_INT >= 31 && a.isAuthenticationRequired() && getSystemService(android.app.KeyguardManager.class).isDeviceLocked()) return false;
        if (c.getString("c").equals("action")) { fire(this, a.actionIntent); return true; }
        RemoteInput input = replyInput(a);
        if (!c.getString("c").equals("reply") || input == null) return false;
        Bundle results = new Bundle();
        results.putCharSequence(input.getResultKey(), c.getString("text"));
        Intent fill = new Intent();
        RemoteInput.addResultsToIntent(a.getRemoteInputs(), fill, results);
        a.actionIntent.send(this, 0, fill);
        return true;
    }

    private static RemoteInput replyInput(Notification.Action a) {
        RemoteInput[] all = a.getRemoteInputs();
        if (all != null) for (RemoteInput r : all) if (r.getAllowFreeFormInput()) return r;
        return null;
    }

    static void fire(Context c, PendingIntent p) throws PendingIntent.CanceledException {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            o.setPendingIntentBackgroundActivityStartMode(android.os.Build.VERSION.SDK_INT >= 36 ? 3 /* ALLOW_ALWAYS */ : android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            p.send(c, 0, null, null, null, null, o.toBundle());
        } else p.send();
    }
}
