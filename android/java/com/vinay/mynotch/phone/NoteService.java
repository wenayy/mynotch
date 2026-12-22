package com.vinay.mynotch.phone;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

    @Override public void onListenerConnected() {
        if (link != null) return;
        calls = new Calls(this, e -> { if (link != null) link.send(e); });
        link = new Link(this, this);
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
        if (link != null) link.stop();
        link = null;
    }

    static void resync() { NoteService s = live; if (s != null && s.link != null) s.link.resync(); }

    // MARK: phone → Mac

    @Override public void onNotificationPosted(StatusBarNotification n, RankingMap ranking) {
        if (link == null) return;
        if (Calls.isCall(n.getNotification())) { calls.posted(n); return; }
        try {
            JSONObject o = describe(n, ranking);
            if (o == null) return;
            String content = o.getString("title") + "\n" + o.getString("text");
            synchronized (sent) { if (content.equals(sent.put(n.getKey(), content))) return; }
            JSONObject icons = new JSONObject();
            addIcon(n.getPackageName(), icons);
            if (icons.length() > 0) o.put("icons", icons);
            link.send(o.put("e", "note"));
        } catch (JSONException ignored) { }
    }

    @Override public void onNotificationRemoved(StatusBarNotification n) {
        if (link == null) return;
        if (Calls.isCall(n.getNotification())) { calls.removed(n); return; }
        synchronized (sent) { if (sent.remove(n.getKey()) == null) return; }
        try { link.send(new JSONObject().put("e", "gone").put("key", n.getKey())); } catch (JSONException ignored) { }
    }

    @Override public JSONObject snapshot() throws JSONException {
        JSONArray notes = new JSONArray();
        JSONObject icons = new JSONObject();
        synchronized (iconsSent) { iconsSent.clear(); }
        StatusBarNotification[] all = getActiveNotifications();
        RankingMap ranking = getCurrentRanking();
        Map<String, String> now = new HashMap<>();
        if (all != null) for (StatusBarNotification n : all) {
            if (Calls.isCall(n.getNotification())) continue;
            JSONObject o = describe(n, ranking);
            if (o == null || notes.length() >= 60) continue;
            notes.put(o);
            now.put(n.getKey(), o.getString("title") + "\n" + o.getString("text"));
            addIcon(n.getPackageName(), icons);
        }
        synchronized (sent) { sent.clear(); sent.putAll(now); }
        JSONObject m = new JSONObject().put("notes", notes).put("icons", icons);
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

    @Override public void command(JSONObject c) { main.post(() -> { try { execute(c); } catch (Exception ignored) { } }); }

    private void execute(JSONObject c) throws Exception {
        switch (c.getString("c")) {
            case "answer": calls.answer(c.getString("id")); return;
            case "decline": case "hangup": calls.end(c.getString("id")); return;
            case "dismiss": cancelNotification(c.getString("key")); return;
        }
        StatusBarNotification[] found = getActiveNotifications(new String[]{c.getString("key")});
        if (found == null || found.length == 0) return;
        Notification.Action a = found[0].getNotification().actions[c.getInt("i")];
        if (c.getString("c").equals("action")) { fire(this, a.actionIntent); return; }
        RemoteInput input = replyInput(a);
        if (!c.getString("c").equals("reply") || input == null) return;
        Bundle results = new Bundle();
        results.putCharSequence(input.getResultKey(), c.getString("text"));
        Intent fill = new Intent();
        RemoteInput.addResultsToIntent(a.getRemoteInputs(), fill, results);
        a.actionIntent.send(this, 0, fill);
    }

    private static RemoteInput replyInput(Notification.Action a) {
        RemoteInput[] all = a.getRemoteInputs();
        if (all != null) for (RemoteInput r : all) if (r.getAllowFreeFormInput()) return r;
        return null;
    }

    static void fire(Context c, PendingIntent p) throws PendingIntent.CanceledException {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            o.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            p.send(c, 0, null, null, null, null, o.toBundle());
        } else p.send();
    }
}
