package com.vinay.mynotch.phone;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.telephony.PhoneNumberUtils;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Text messages written on the Mac. Android files them in your normal Messages app. */
final class Sms {
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private Sms() { }

    static boolean allowed(Context c) { return c.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED; }
    static boolean contacts(Context c) { return c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED; }

    /**
     * Texts can do more than chat: banks and UPI apps take one from your SIM as proof that it's you. So the Mac
     * alone can only text people you know. Anyone else needs a tap on the phone, and service numbers never work.
     */
    static void send(Context c, String id, String to, String text, Consumer<JSONObject> out) {
        worker.execute(() -> {
            String problem;
            try { problem = refuse(c, to); if (problem == null) { if (known(c, to)) problem = start(c, id, to, text, out); else problem = ask(c, id, to, text, out); } }
            catch (RuntimeException e) { problem = "Your phone couldn't send it"; }
            if (problem != null) report(out, id, problem);
        });
    }

    private static final ArrayDeque<Long> recent = new ArrayDeque<>();       // on the worker only

    private static String refuse(Context c, String to) {
        if (!allowed(c)) return "Allow text messages in MyNotch on your phone";
        String n = PhoneNumberUtils.stripSeparators(to);
        if (!PhoneNumberUtils.isGlobalPhoneNumber(n)) return "That isn't a phone number";
        if (PhoneNumberUtils.isEmergencyNumber(n)) return "MyNotch doesn't text emergency numbers";
        if (n.replaceAll("\\D", "").length() < 7) return "MyNotch doesn't text service numbers";
        long now = SystemClock.elapsedRealtime();
        while (!recent.isEmpty() && now - recent.peek() > 60_000) recent.poll();
        if (recent.size() >= 5) return "Five texts a minute at most";
        recent.add(now);
        return null;
    }

    private static boolean known(Context c, String to) {
        if (!contacts(c)) return false;
        try (Cursor q = c.getContentResolver().query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(to)), new String[]{ContactsContract.PhoneLookup._ID}, null, null, null)) {
            return q != null && q.moveToFirst();
        }
    }

    /** "Send this text?" on the phone. Nothing goes out without that tap. */
    private static String ask(Context c, String id, String to, String text, Consumer<JSONObject> out) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!nm.areNotificationsEnabled()) return "Not one of your contacts. Allow MyNotch to notify you, so you can confirm it on the phone";
        nm.createNotificationChannel(new NotificationChannel("confirm", "Confirm texts from your Mac", NotificationManager.IMPORTANCE_HIGH));
        String action = "com.vinay.mynotch.phone.ASK." + id;
        Handler main = new Handler(Looper.getMainLooper());
        boolean[] done = {false};
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context x, Intent i) {
                if (done[0]) return;
                done[0] = true;
                c.unregisterReceiver(this);
                main.removeCallbacksAndMessages(null);
                nm.cancel(id, 3);
                if (i == null || !i.getBooleanExtra("yes", false)) { report(out, id, i == null ? "You didn't confirm it on your phone" : "You stopped it on your phone"); return; }
                worker.execute(() -> {
                    String problem;
                    try { problem = start(c, id, to, text, out); } catch (RuntimeException e) { problem = "Your phone couldn't send it"; }
                    if (problem != null) report(out, id, problem);
                });
            }
        };
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, new IntentFilter(action), null, main, Context.RECEIVER_NOT_EXPORTED); else c.registerReceiver(r, new IntentFilter(action), null, main);
        main.postDelayed(() -> r.onReceive(c, null), 120_000);
        PendingIntent yes = PendingIntent.getBroadcast(c, 1, new Intent(action).setPackage(c.getPackageName()).putExtra("yes", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        PendingIntent no = PendingIntent.getBroadcast(c, 2, new Intent(action).setPackage(c.getPackageName()), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
        Notification.Action.Builder send = new Notification.Action.Builder(null, "Send", yes);
        if (Build.VERSION.SDK_INT >= 31) send.setAuthenticationRequired(true);
        nm.notify(id, 3, new Notification.Builder(c, "confirm").setSmallIcon(R.drawable.i_message).setContentTitle("Text " + to + " from your Mac?").setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text + "\n\nNot one of your contacts. If you didn't write this, don't send it.")).setDeleteIntent(no)
                .addAction(new Notification.Action.Builder(null, "Don't send", no).build()).addAction(send.build()).build());
        try { out.accept(new JSONObject().put("e", "sms").put("id", id).put("ask", true)); } catch (JSONException ignored) { }
        return null;
    }

    /** After declining a call: works out who that was, then texts them. */
    static void answer(Context c, String id, Uri person, String name, String text, Consumer<JSONObject> out) {
        worker.execute(() -> {
            String to = null;
            try { to = number(c, person, name); } catch (RuntimeException ignored) { }
            if (to == null) { report(out, id, "Couldn't find " + (name.isEmpty() ? "the caller" : name) + "'s number"); return; }
            // They just called, so no need to ask.
            String problem;
            try { problem = refuse(c, to); if (problem == null) problem = start(c, id, to, text, out); } catch (RuntimeException e) { problem = "Your phone couldn't send it"; }
            if (problem != null) report(out, id, problem);
        });
    }

    private static void report(Consumer<JSONObject> out, String id, String problem) {
        try { out.accept(new JSONObject().put("e", "sms").put("id", id).put("ok", problem == null).put("why", problem)); } catch (JSONException ignored) { }
    }

    /** Null once it's on its way; the radio's answer follows. */
    private static String start(Context c, String id, String to, String text, Consumer<JSONObject> out) {
        int sub = SubscriptionManager.getDefaultSmsSubscriptionId();
        if (sub < 0) sub = SubscriptionManager.getDefaultSubscriptionId();          // two SIMs set to "ask every time"
        if (sub < 0) return "No SIM card is ready";
        SmsManager m = Build.VERSION.SDK_INT >= 31 ? c.getSystemService(SmsManager.class).createForSubscriptionId(sub) : SmsManager.getSmsManagerForSubscriptionId(sub);
        ArrayList<String> parts = m.divideMessage(text);
        String action = "com.vinay.mynotch.phone.SENT." + id;
        Handler main = new Handler(Looper.getMainLooper());
        BroadcastReceiver r = new BroadcastReceiver() {
            private int left = parts.size();
            private String problem;
            @Override public void onReceive(Context x, Intent i) {
                int code = getResultCode();
                if (code != Activity.RESULT_OK && problem == null) problem = why(code);
                if (--left > 0) return;
                c.unregisterReceiver(this);
                report(out, id, problem);
            }
        };
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, new IntentFilter(action), null, main, Context.RECEIVER_NOT_EXPORTED); else c.registerReceiver(r, new IntentFilter(action), null, main);
        ArrayList<PendingIntent> sent = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++)
            sent.add(PendingIntent.getBroadcast(c, i, new Intent(action).setPackage(c.getPackageName()), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
        try { m.sendMultipartTextMessage(to, null, parts, sent, null); }
        catch (RuntimeException e) { c.unregisterReceiver(r); throw e; }
        return null;
    }

    private static String why(int code) {
        switch (code) {
            case SmsManager.RESULT_ERROR_RADIO_OFF: return "Your phone is in airplane mode";
            case SmsManager.RESULT_ERROR_NO_SERVICE: return "Your phone has no signal";
            case SmsManager.RESULT_ERROR_LIMIT_EXCEEDED: return "Android stopped it: too many texts in a short time";
            default: return "Your carrier refused it (" + code + ")";
        }
    }

    // Contacts: looked up only while you type a name on the Mac, never copied over as a whole.

    static void find(Context c, String query, Consumer<JSONObject> out) {
        worker.execute(() -> {
            JSONArray list = new JSONArray();
            try {
                Map<String, JSONObject> seen = new LinkedHashMap<>();
                if (contacts(c) && !query.trim().isEmpty()) try (Cursor q = c.getContentResolver().query(Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(query.trim())),
                        new String[]{Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL}, null, null, Phone.STARRED + " DESC, " + Phone.DISPLAY_NAME)) {
                    while (q != null && q.moveToNext() && seen.size() < 8) {
                        String number = PhoneNumberUtils.stripSeparators(String.valueOf(q.getString(1)));
                        String key = number.length() > 9 ? number.substring(number.length() - 9) : number;       // +91 98… and 098… are one person
                        if (!number.isEmpty()) seen.putIfAbsent(key, new JSONObject().put("name", q.getString(0)).put("number", number)
                                .put("label", Phone.getTypeLabel(c.getResources(), q.getInt(2), q.getString(3)).toString()));
                    }
                }
                for (JSONObject o : seen.values()) list.put(o);
            } catch (JSONException | RuntimeException ignored) { }
            try { out.accept(new JSONObject().put("e", "contacts").put("query", query).put("list", list)); } catch (JSONException ignored) { }
        });
    }

    /** Null rather than a guess: a text to the wrong person is worse than none. */
    private static String number(Context c, Uri person, String name) {
        if (person != null && "tel".equals(person.getScheme())) return person.getSchemeSpecificPart();
        String plain = PhoneNumberUtils.stripSeparators(name);
        if (plain.length() >= 5 && name.matches("[0-9+()\\-\\s.]+")) return plain;
        if (!contacts(c) || name.isEmpty()) return null;
        Map<String, String> mobile = new LinkedHashMap<>(), all = new LinkedHashMap<>();
        try (Cursor q = c.getContentResolver().query(Phone.CONTENT_URI, new String[]{Phone.NUMBER, Phone.TYPE}, ContactsContract.Contacts.DISPLAY_NAME + " = ?", new String[]{name}, null)) {
            while (q != null && q.moveToNext()) {
                String n = PhoneNumberUtils.stripSeparators(String.valueOf(q.getString(0)));
                String key = n.length() > 9 ? n.substring(n.length() - 9) : n;
                all.put(key, n);
                if (q.getInt(1) == Phone.TYPE_MOBILE) mobile.put(key, n);
            }
        }
        if (mobile.size() == 1) return mobile.values().iterator().next();
        return all.size() == 1 ? all.values().iterator().next() : null;
    }
}
