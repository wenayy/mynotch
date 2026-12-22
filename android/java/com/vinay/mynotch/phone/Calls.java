package com.vinay.mynotch.phone;

import android.Manifest;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One incoming call at a time, from either source: the SIM (Android says it's ringing; the dialer's
 * notification has the name) or an app like WhatsApp (its call notification has everything).
 * Runs on the main thread. Calls you started on the phone yourself are ignored.
 */
final class Calls {
    private static final Pattern ANSWER = Pattern.compile("answer|accept", Pattern.CASE_INSENSITIVE);
    private static final Pattern END = Pattern.compile("declin|reject|hang ?up|\\bend\\b|dismiss", Pattern.CASE_INSENSITIVE);
    private static final int INCOMING = 1, ONGOING = 2;

    private final Context ctx;
    private final Consumer<JSONObject> out;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int counter;

    private volatile String id;                 // null when there's no call
    private volatile String name = "", app = "", state = "";
    private String pkg = "", key = "";
    private boolean phoneApp;                   // a normal phone call, whichever system app announced it
    private boolean sim;                        // …and Android tells us itself when it connects and ends
    private Uri person;                         // who, as a phone number or contact, if the notification says
    private PendingIntent answer, end;
    private boolean ending;                     // you ended it from the Mac
    private boolean simRinging;
    private boolean busy;                       // a phone call is connected
    private final Supplier<StatusBarNotification[]> showing;

    Calls(Context c, Supplier<StatusBarNotification[]> showing, Consumer<JSONObject> out) { ctx = c; this.showing = showing; this.out = out; }

    static boolean isCall(Notification n) {
        String template = n.extras.getString(Notification.EXTRA_TEMPLATE, "");
        return Notification.CATEGORY_CALL.equals(n.category) || template.endsWith("CallStyle");
    }

    JSONObject current() throws JSONException {
        String i = id;
        return i == null ? null : new JSONObject().put("e", "call").put("id", i).put("state", state).put("name", name).put("app", app);
    }

    String id() { return id; }
    String name() { return name; }
    Uri person() { return person; }
    boolean ringing() { return id != null && state.equals("ringing"); }

    private void tell() { try { JSONObject o = current(); if (o != null) out.accept(o); } catch (JSONException ignored) { } }

    private void begin(String fromPkg, boolean fromPhoneApp) {
        id = System.currentTimeMillis() + "-" + (++counter);
        pkg = fromPkg;
        phoneApp = fromPhoneApp;
        sim = fromPhoneApp && hearsSim();
        app = fromPhoneApp ? "Phone" : NoteService.appName(ctx, fromPkg);
        name = "";
        state = "ringing";
        answer = end = null;
        person = null;
        ending = false;
        key = "";
    }

    private void finish() {
        if (id == null) return;
        try { out.accept(new JSONObject().put("e", "call").put("id", id).put("state", "ended")); } catch (JSONException ignored) { }
        id = null;
    }

    // From the call's own notification.

    void posted(StatusBarNotification s) {
        Notification n = s.getNotification();
        Bundle x = n.extras;
        PendingIntent yes = x.getParcelable("android.answerIntent");
        PendingIntent no = x.getParcelable("android.declineIntent");
        PendingIntent hang = x.getParcelable("android.hangUpIntent");
        for (int i = 0; n.actions != null && i < n.actions.length; i++) {
            String t = String.valueOf(n.actions[i].title);
            if (yes == null && ANSWER.matcher(t).find()) yes = n.actions[i].actionIntent;
            else if (no == null && hang == null && END.matcher(t).find()) no = n.actions[i].actionIntent;
        }
        int type = x.getInt("android.callType", 0);
        boolean fromPhone = isPhoneApp(s.getPackageName());
        boolean same = id != null && (fromPhone ? phoneApp : pkg.equals(s.getPackageName()));
        boolean ringing = type == INCOMING || (type == 0 && (yes != null || (fromPhone && simRinging)));
        boolean ongoing = type == ONGOING || (type == 0 && !ringing && s.isOngoing());      // not a "Missed call" left behind

        if (ringing) {
            // Call waiting: Android would end the call you're on, not the new one. Leave that choice to the phone.
            if (fromPhone && (busy || (same && state.equals("active")))) return;
            // WhatsApp also makes Android say "ringing"; if we guessed a normal call before its notification came, correct that.
            if (!fromPhone && id != null && phoneApp && key.isEmpty()) { begin(s.getPackageName(), false); same = true; }
            if (id != null && !same) return;      // second call while one is up: the phone handles it
            if (id == null) begin(s.getPackageName(), fromPhone);
        } else if (!same) return;

        String who = caller(x);
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            Person one = x.getParcelable("android.callPerson");
            if (one != null && one.getUri() != null) person = Uri.parse(one.getUri());
        }
        boolean changed = false;
        if (!who.isEmpty() && !who.equals(name)) { name = who; changed = true; }
        if (ongoing && state.equals("ringing") && !(sim && simRinging)) { state = "active"; changed = true; }
        if (yes != null) answer = yes;
        if (hang != null) end = hang; else if (no != null) end = no;
        boolean first = key.isEmpty();
        key = s.getKey();
        if (changed || first) tell();
    }

    void removed(StatusBarNotification s) {
        if (id == null || sim || !s.getKey().equals(key)) return;
        // WhatsApp swaps its ringing notification for an ongoing one; give that a moment to appear.
        String was = id, k = key;
        main.postDelayed(() -> { if (was.equals(id) && k.equals(key)) finish(); }, ending ? 0 : 1500);
    }

    private static String caller(Bundle x) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            Person p = x.getParcelable("android.callPerson");
            if (p != null && p.getName() != null) return p.getName().toString();
        }
        CharSequence t = x.getCharSequence(Notification.EXTRA_TITLE), b = x.getCharSequence(Notification.EXTRA_TEXT);
        String title = t == null ? "" : t.toString().trim(), text = b == null ? "" : b.toString().trim();
        return title.toLowerCase().matches(".*(incoming|ringing|calling).*") && !text.isEmpty() ? text : title;
    }

    // From Android itself, for SIM calls.

    void simState(String s) {
        if (TelephonyManager.EXTRA_STATE_RINGING.equals(s)) {
            if (simRinging || busy) return;
            simRinging = true;
            // The dialer's notification usually lands first with the name; don't wait long if it doesn't.
            main.postDelayed(() -> {
                if (!simRinging || id != null) return;
                StatusBarNotification[] all = showing.get();      // it may have come before we knew it was ringing
                if (all != null) for (StatusBarNotification n : all) if (isCall(n.getNotification()) && isPhoneApp(n.getPackageName())) posted(n);
                if (id != null) return;
                begin("", true);
                tell();
            }, 600);
        } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(s)) {
            simRinging = false;
            busy = true;
            if (id != null && sim && state.equals("ringing")) { state = "active"; tell(); }
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(s)) {
            simRinging = false;
            busy = false;
            if (sim) finish();
        }
    }

    /** Samsung, Xiaomi, OnePlus and others announce calls from a separate "incallui" app, not the dialer. */
    private boolean isPhoneApp(String p) {
        return p.equals(telecom().getDefaultDialerPackage()) || p.contains("incallui") || p.endsWith(".dialer")
                || p.equals("com.android.phone") || p.equals("com.android.server.telecom");
    }
    private TelecomManager telecom() { return (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE); }
    /** Without this permission we never learn that a SIM call ended, so treat it like an app call. */
    private boolean hearsSim() { return ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED; }
    private boolean mayControl() { return ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED; }

    // From the Mac. The id check stops a late click from touching a different call.

    @SuppressWarnings("deprecation")    // no replacement exists for apps that aren't the dialer
    void answer(String which) throws Exception {
        if (!which.equals(id) || !state.equals("ringing")) return;
        if (phoneApp && mayControl()) telecom().acceptRingingCall();
        else if (answer != null) NoteService.fire(ctx, answer);
    }

    @SuppressWarnings("deprecation")
    void end(String which) throws Exception {
        if (!which.equals(id)) return;
        ending = true;
        if (phoneApp && mayControl() && android.os.Build.VERSION.SDK_INT >= 28) telecom().endCall();
        else if (end != null) NoteService.fire(ctx, end);
    }
}
