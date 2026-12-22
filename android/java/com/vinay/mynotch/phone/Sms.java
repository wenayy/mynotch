package com.vinay.mynotch.phone;

import android.Manifest;
import android.app.Activity;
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
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.telephony.PhoneNumberUtils;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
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

    static void send(Context c, String id, String to, String text, Consumer<JSONObject> out) {
        worker.execute(() -> {
            String problem;
            try { problem = start(c, id, to, text, out); }
            catch (RuntimeException e) { problem = "Your phone couldn't send it"; }
            if (problem != null) report(out, id, problem);
        });
    }

    /** After declining a call: works out who that was, then texts them. */
    static void answer(Context c, String id, Uri person, String name, String text, Consumer<JSONObject> out) {
        worker.execute(() -> {
            String to = null;
            try { to = number(c, person, name); } catch (RuntimeException ignored) { }
            if (to == null) report(out, id, "Couldn't find " + (name.isEmpty() ? "the caller" : name) + "'s number"); else send(c, id, to, text, out);
        });
    }

    private static void report(Consumer<JSONObject> out, String id, String problem) {
        try { out.accept(new JSONObject().put("e", "sms").put("id", id).put("ok", problem == null).put("why", problem)); } catch (JSONException ignored) { }
    }

    /** Null once it's on its way; the radio's answer follows. */
    private static String start(Context c, String id, String to, String text, Consumer<JSONObject> out) {
        if (!allowed(c)) return "Allow text messages in MyNotch on your phone";
        if (!PhoneNumberUtils.isGlobalPhoneNumber(PhoneNumberUtils.stripSeparators(to))) return "That isn't a phone number";
        if (PhoneNumberUtils.isEmergencyNumber(to)) return "MyNotch doesn't text emergency numbers";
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
