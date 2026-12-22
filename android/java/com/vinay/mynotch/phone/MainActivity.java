package com.vinay.mynotch.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Pairing and a short setup list. After that there's no reason to open this again. */
public final class MainActivity extends Activity {
    private static final int TEXT = 0xFFF5F5F7, MUTED = 0xFFA1A1A6, CARD = 0xFF1C1C1E, CORAL = 0xFFD97757, GREEN = 0xFF34D35F;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private String shown = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.addView(page);
        scroll.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(dp(22), i.getSystemWindowInsetTop() + dp(28), dp(22), i.getSystemWindowInsetBottom() + dp(28));
            return i;
        });
        setContentView(scroll);
        if (b == null && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) offerPairing(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); offerPairing(i); }
    @Override protected void onResume() { super.onResume(); shown = ""; tick(); }
    @Override protected void onPause() { ui.removeCallbacksAndMessages(null); super.onPause(); }

    /** Any web page can fire our link, so pairing always asks: a hostile one would send notifications elsewhere. */
    private void offerPairing(Intent i) {
        if (i == null || !Intent.ACTION_VIEW.equals(i.getAction())) return;
        Pairing p = Pairing.parse(i.getData());
        AlertDialog.Builder d = new AlertDialog.Builder(this);
        if (p == null) {
            d.setTitle("That code didn't work").setMessage("Open the Phone tab in MyNotch on your Mac and scan the code again.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        d.setTitle("Connect to your Mac?")
                .setMessage("This phone's notifications and calls will show on the Mac whose code you just scanned. If you didn't scan a code, tap Cancel.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Connect", (x, w) -> { p.save(this); NoteService.resync(); shown = ""; tick(); })
                .show();
    }

    private boolean notes() {
        String on = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return on != null && on.contains(getPackageName() + "/");
    }
    private boolean calls() {
        return checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean battery() { return ((PowerManager) getSystemService(POWER_SERVICE)).isIgnoringBatteryOptimizations(getPackageName()); }
    private boolean told() { return Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED; }
    private boolean overlay() { return Settings.canDrawOverlays(this); }

    private void tick() {
        ui.removeCallbacksAndMessages(null);
        boolean paired = Pairing.load(this) != null;
        String now = paired + " " + notes() + calls() + battery() + overlay() + told() + Link.status + Link.macName;
        if (!now.equals(shown)) { shown = now; draw(paired); }
        ui.postDelayed(this::tick, 1000);
    }

    private void draw(boolean paired) {
        page.removeAllViews();
        page.addView(text("MyNotch", 30, TEXT, true));
        if (!paired) {
            page.addView(gap(10));
            page.addView(text("Your calls and messages, in your Mac's notch.", 17, TEXT, false));
            page.addView(gap(28));
            page.addView(text("Connect your Mac", 20, TEXT, true));
            page.addView(gap(6));
            page.addView(text("On the Mac, hover the notch and open the Phone tab. Scan the code there with this phone's camera.", 16, MUTED, false));
            return;
        }
        page.addView(gap(6));
        page.addView(status());
        page.addView(gap(24));

        step("Notifications", notes() ? "Your Mac shows what arrives, even on Do Not Disturb." : "Let MyNotch read notifications so your Mac can show them.",
                notes(), "Allow", this::askNotes);
        if (!notes() && Build.VERSION.SDK_INT >= 33) {
            page.addView(text("If Android says \"Restricted setting\": open App info, tap ⋮ at the top right, choose \"Allow restricted settings\", then come back and tap Allow again.", 14, MUTED, false));
            page.addView(gap(8));
            page.addView(button("Open App info", false, () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self()))));
            page.addView(gap(14));
        }
        step("Calls", calls() ? "Answer and decline from the notch." : "See who's calling, and answer or decline from the Mac.",
                calls(), "Allow", this::askCalls);
        step("Stay connected", battery() ? "Android won't put the link to sleep." : "Stops Android from cutting the link when the phone is idle.",
                battery(), "Allow", () -> open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self())));
        step("WhatsApp and other app calls (optional)", overlay() ? "Their call screen can open when you answer on the Mac."
                        : "Android needs \"Display over other apps\" to open their call screen when you answer on the Mac.",
                overlay(), "Allow", () -> open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, self())));

        step("Files from your Mac (optional)", told() ? "They land in Downloads › MyNotch, and you get told." : "They land in Downloads › MyNotch. Allow this to get told when one arrives.",
                told(), "Allow", () -> ask("askedNotify", Manifest.permission.POST_NOTIFICATIONS));

        page.addView(gap(12));
        page.addView(text("Send anything to your Mac", 20, TEXT, true));
        page.addView(gap(6));
        page.addView(text("In Photos, Files or any app, tap Share and pick MyNotch. Videos, photos, PDFs, links and text all work, up to 2 GB each. Or select text anywhere and pick Send to Mac.", 16, MUTED, false));
        page.addView(gap(28));
        page.addView(button("Disconnect this Mac", false, () -> new AlertDialog.Builder(this)
                .setTitle("Disconnect this Mac?").setMessage("Notifications and calls stop showing there. Scan the code again to reconnect.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Disconnect", (d, w) -> { Pairing.forget(this); NoteService.resync(); }).show()));
    }

    private View status() {
        String s;
        int c = MUTED;
        if (!notes()) s = "Finish the steps below to connect.";
        else switch (Link.status) {
            case CONNECTED: s = "Connected to " + Link.macName; c = GREEN; break;
            case REJECTED: s = "The Mac forgot this phone. Scan its code again."; c = 0xFFFFB547; break;
            default: s = "Looking for your Mac. Keep it on this phone's hotspot or the same Wi-Fi.";
        }
        return text(s, 16, c, false);
    }

    private void askNotes() {
        ComponentName me = new ComponentName(this, NoteService.class);
        if (Build.VERSION.SDK_INT >= 30) {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, me.flattenToString());
            if (open(i)) return;
        }
        open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    private void askCalls() { ask("askedCalls", Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS); }

    private void ask(String memo, String... permissions) {
        boolean again = Pairing.prefs(this).getBoolean(memo, false);
        for (String p : permissions) if (shouldShowRequestPermissionRationale(p)) again = false;
        if (again) open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self()));      // Android won't ask twice
        else requestPermissions(permissions, 1);
        Pairing.prefs(this).edit().putBoolean(memo, true).apply();
    }

    private Uri self() { return Uri.fromParts("package", getPackageName(), null); }

    private boolean open(Intent i) {
        try { startActivity(i); return true; } catch (ActivityNotFoundException | SecurityException e) { return false; }
    }

    // Small view helpers.

    private void step(String title, String body, boolean done, String label, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(18), dp(16), dp(14), dp(16));
        row.setBackground(round(CARD, 18));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(text(title, 17, TEXT, true));
        words.addView(text(body, 14, MUTED, false));
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        View end = done ? text("✓", 20, GREEN, true) : button(label, true, action);
        if (done) end.setContentDescription("Done");
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = dp(12);
        row.addView(end, p);
        page.addView(row, new LinearLayout.LayoutParams(-1, -2));
        page.addView(gap(10));
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.12f);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private Button button(String s, boolean prominent, Runnable action) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(prominent ? Color.BLACK : TEXT);
        b.setBackground(round(prominent ? CORAL : 0xFF2C2C2E, 24));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(20), 0, dp(20), 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(48)));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private View gap(int h) { View v = new View(this); v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h))); return v; }
    private GradientDrawable round(int color, int r) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(r)); return d; }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
