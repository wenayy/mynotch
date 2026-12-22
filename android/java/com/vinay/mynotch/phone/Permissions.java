package com.vinay.mynotch.phone;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Everything Android asks you about, with the reason next to it. */
final class Permissions extends Page {
    private final LinearLayout list;
    private String drawn = "";

    Permissions(MainActivity app) {
        super(app);
        title("Permissions", true);
        list = ui.column();
        body.addView(list, new LinearLayout.LayoutParams(-1, -2));
    }

    private static boolean has(Context c, String p) { return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    static boolean notes(Context c) {
        String on = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return on != null && on.contains(c.getPackageName() + "/");
    }
    static boolean calls(Context c) { return has(c, Manifest.permission.READ_PHONE_STATE) && has(c, Manifest.permission.ANSWER_PHONE_CALLS); }
    static boolean battery(Context c) { return c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName()); }
    static boolean told(Context c) { return Build.VERSION.SDK_INT < 33 || has(c, Manifest.permission.POST_NOTIFICATIONS); }

    /** The ones the main features can't do without. */
    static int missing(Context c) { return (notes(c) ? 0 : 1) + (calls(c) ? 0 : 1) + (battery(c) ? 0 : 1) + (Settings.canDrawOverlays(c) ? 0 : 1); }

    @Override void refresh() {
        String now = notes(app) + "" + calls(app) + battery(app) + Settings.canDrawOverlays(app) + told(app) + Sms.allowed(app) + Sms.contacts(app) + Shots.allowed(app);
        if (now.equals(drawn)) return;
        drawn = now;
        Ui.clear(list);
        list.addView(ui.heading("Needed"));
        LinearLayout g = ui.group();
        row(g, R.drawable.i_bell, "Notifications", "Shows your messages on the Mac, even on Do Not Disturb.", notes(app), () -> askNotes(app));
        row(g, R.drawable.i_call, "Calls", "See who's calling, answer and decline from the notch.", calls(app), () -> ask(app, "askedCalls", Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS));
        row(g, R.drawable.i_battery, "Stay connected", "Stops Android from cutting the link when the phone is idle.", battery(app),
                () -> open(app, new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self(app))));
        row(g, R.drawable.i_phone, "Display over other apps", "Opens WhatsApp's call screen when you answer on the Mac.", Settings.canDrawOverlays(app),
                () -> open(app, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, self(app))));
        list.addView(g, new LinearLayout.LayoutParams(-1, -2));
        if (!notes(app) && Build.VERSION.SDK_INT >= 33) {
            TextView t = ui.text("Android says \"Restricted setting\"? Open App info, tap ⋮ at the top right, choose \"Allow restricted settings\", then try again.", 14, ui.muted, false);
            t.setPadding(ui.dp(6), 0, ui.dp(6), 0);
            list.addView(t, ui.below(12));
            View b = ui.button("Open App info", false, () -> open(app, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self(app))));
            list.addView(b, ui.below(10));
        }
        list.addView(ui.heading("Extras"));
        LinearLayout x = ui.group();
        row(x, R.drawable.i_message, "Text messages", "Send texts you write on the Mac. Only sends, never reads. Numbers outside your contacts need a tap here.", Sms.allowed(app), () -> ask(app, "askedSms", Manifest.permission.SEND_SMS));
        row(x, R.drawable.i_search, "Contacts", "Find people by name when you text from the Mac.", Sms.contacts(app), () -> ask(app, "askedContacts", Manifest.permission.READ_CONTACTS));
        row(x, R.drawable.i_down, "Notify you", "Tells you when a file from your Mac has arrived.", told(app), () -> ask(app, "askedNotify", Manifest.permission.POST_NOTIFICATIONS));
        row(x, R.drawable.i_shot, "Photos", "Only for sending new screenshots by themselves. Choose \"Allow all\".", Shots.allowed(app), () -> askPhotos(app));
        list.addView(x, new LinearLayout.LayoutParams(-1, -2));
    }

    private void row(LinearLayout g, int icon, String title, String why, boolean done, Runnable go) {
        LinearLayout r = ui.row();
        r.setPadding(ui.dp(18), ui.dp(14), ui.dp(12), ui.dp(14));
        r.addView(ui.icon(icon, ui.tint, 22));
        LinearLayout w = ui.column();
        w.addView(ui.text(title, 16, ui.text, true));
        w.addView(ui.text(why, 13.5f, ui.muted, false), ui.below(3));
        LinearLayout.LayoutParams p = ui.fill();
        p.leftMargin = ui.dp(16);
        p.rightMargin = ui.dp(10);
        r.addView(w, p);
        if (done) { View v = ui.icon(R.drawable.i_check, ui.good, 24); v.setContentDescription("Allowed"); LinearLayout.LayoutParams q = ui.size(24, 24); q.rightMargin = ui.dp(12); r.addView(v, q); }
        else { TextView b = ui.button("Allow", true, go); b.setContentDescription("Allow " + title); r.addView(b, ui.size(-2, 48)); }
        ui.into(g, r);
    }

    static void askNotes(Activity a) {
        if (Build.VERSION.SDK_INT >= 30 && open(a, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, new ComponentName(a, NoteService.class).flattenToString()))) return;
        open(a, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    static void askPhotos(Activity a) { ask(a, "askedPhotos", Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES : Manifest.permission.READ_EXTERNAL_STORAGE); }

    static void ask(Activity a, String memo, String... permissions) {
        boolean again = Prefs.on(a, memo, false);
        for (String p : permissions) if (a.shouldShowRequestPermissionRationale(p)) again = false;
        if (again) open(a, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self(a)));      // Android won't ask twice
        else a.requestPermissions(permissions, 1);
        Prefs.set(a, memo, true);
    }

    private static Uri self(Context c) { return Uri.fromParts("package", c.getPackageName(), null); }

    private static boolean open(Activity a, Intent i) { try { a.startActivity(i); return true; } catch (ActivityNotFoundException | SecurityException e) { return false; } }
}
