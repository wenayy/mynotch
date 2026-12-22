package com.vinay.mynotch.phone;

import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Settings: what the Mac does with calls and messages, what happens by itself, and how this app looks. */
final class Controls extends Page {
    private final List<Runnable> bind = new ArrayList<>();
    private final List<View> needMac = new ArrayList<>();
    private final TextView away;

    Controls(MainActivity app) {
        super(app);
        title("Settings", false);
        away = ui.text("", 14.5f, ui.muted, false);
        away.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14));
        away.setBackground(ui.round(ui.surface, 24));
        body.addView(away, ui.below(8));

        body.addView(ui.heading("When someone calls"));
        LinearLayout calls = mac();
        macSwitch(calls, R.drawable.i_call, "Show calls in the notch", null, "calls", true);
        macSwitch(calls, R.drawable.i_bell, "Ring on the Mac", "Just the ringing. You talk on this phone.", "sound", true);
        link(calls, R.drawable.i_music, "Ringtone", this::tone, () -> app.push(new Tones(app)));
        volume(calls);
        macSwitch(calls, R.drawable.i_hold, "Pause the Mac's music", "It starts again after the call.", "music", true);

        body.addView(ui.heading("Messages in the notch"));
        LinearLayout notes = mac();
        macSwitch(notes, R.drawable.i_message, "Alert me", null, "alerts", true);
        macSwitch(notes, R.drawable.i_text, "Show what they say", "Off shows only the name and the app.", "text", true);
        link(notes, R.drawable.i_apps, "Apps", () -> { int n = Mac.map(app, "rules").length(); return n == 0 ? "Important ones pop up" : n + " changed"; }, () -> app.push(new Apps(app)));
        link(notes, R.drawable.i_pause, "Pause alerts", () -> { long t = Mac.pausedUntil(app); return t == 0 ? "Off" : "Until " + android.text.format.DateFormat.getTimeFormat(app).format(t); }, this::askPause);

        body.addView(ui.heading("Automatic"));
        LinearLayout auto = ui.group();
        body.addView(auto, new LinearLayout.LayoutParams(-1, -2));
        if (Build.VERSION.SDK_INT >= 29) toggle(auto, R.drawable.i_shot, "Send new screenshots", "They land on the Mac's Shelf.", () -> Prefs.on(app, "shots", false) && Shots.allowed(app), on -> {
            Prefs.set(app, "shots", on);
            if (on && !Shots.allowed(app)) Permissions.askPhotos(app);
            NoteService.settings();
        });
        View clip = macSwitch(auto, R.drawable.i_copy, "Copy on the Mac, paste here", "Every text you copy there. Passwords are skipped.", "clip", false);
        View batt = macSwitch(auto, R.drawable.i_battery, "Tell the Mac about my battery", "At 20 percent, and when it's full.", "battery", true);
        needMac.add(clip);
        needMac.add(batt);
        toggle(auto, R.drawable.i_down, "Tell me when a file arrives", null, () -> Prefs.on(app, "tell", true) && Permissions.told(app), on -> {
            Prefs.set(app, "tell", on);
            if (on && !Permissions.told(app)) Permissions.ask(app, "askedNotify", android.Manifest.permission.POST_NOTIFICATIONS);
        });

        body.addView(ui.heading("Privacy"));
        LinearLayout safe = ui.group();
        body.addView(safe, new LinearLayout.LayoutParams(-1, -2));
        toggle(safe, R.drawable.i_lock, "Hide codes and OTPs", "Login and bank codes never leave this phone. The Mac only sees that one came.", () -> Prefs.on(app, "hideCodes", true), on -> {
            Prefs.set(app, "hideCodes", on);
            NoteService.resync();
        });

        body.addView(ui.heading("Look"));
        LinearLayout look = ui.group();
        look.addView(themes());
        look.addView(colours());
        body.addView(look, new LinearLayout.LayoutParams(-1, -2));

        body.addView(ui.heading("This phone"));
        LinearLayout self = ui.group();
        link(self, R.drawable.i_lock, "Permissions", () -> { int n = Permissions.missing(app); return n == 0 ? "All set" : n + " left"; }, () -> app.push(new Permissions(app)));
        if (Build.VERSION.SDK_INT >= 33) link(self, R.drawable.i_paste, "Quick Settings button", () -> "Add", () -> app.getSystemService(StatusBarManager.class).requestAddTileService(
                new ComponentName(app, ClipTile.class), "Paste to Mac", Icon.createWithResource(app, R.drawable.i_paste), app.getMainExecutor(), r -> { if (r == 1) ClipActivity.say(app, "It's already there."); }));
        link(self, R.drawable.i_unlink, "Disconnect this Mac", () -> "", () -> new AlertDialog.Builder(app, app.dialog())
                .setTitle("Disconnect this Mac?").setMessage("Calls, messages and files stop going there. To connect again, scan a new code on the Mac.")
                .setNegativeButton("Cancel", null).setPositiveButton("Disconnect", (d, w) -> app.disconnect()).show());
        body.addView(self, new LinearLayout.LayoutParams(-1, -2));

        TextView v = ui.text("MyNotch " + app.version(), 13, ui.muted, false);
        v.setGravity(Gravity.CENTER);
        body.addView(v, ui.below(24));
    }

    @Override void refresh() {
        boolean on = Link.status == Link.Status.CONNECTED && Mac.known(app);
        for (View v : needMac) if (v.isEnabled() != on) enable(v, on);
        Ui.show(away, !on);
        Ui.put(away, Link.status == Link.Status.CONNECTED ? "Update MyNotch on your Mac to change its settings from here." : "Your Mac isn't reachable right now. Its settings can change once it's back.");
        for (Runnable r : bind) r.run();
    }

    private static void enable(View v, boolean on) {
        v.setEnabled(on);
        if (v.getParent() == null || !(v instanceof android.view.ViewGroup)) return;
        v.setAlpha(on ? 1 : 0.55f);
        deep((android.view.ViewGroup) v, on);
    }
    private static void deep(android.view.ViewGroup g, boolean on) {
        for (int i = 0; i < g.getChildCount(); i++) { View c = g.getChildAt(i); c.setEnabled(on); if (c instanceof android.view.ViewGroup) deep((android.view.ViewGroup) c, on); }
    }

    private LinearLayout mac() { LinearLayout g = ui.group(); body.addView(g, new LinearLayout.LayoutParams(-1, -2)); needMac.add(g); return g; }

    private LinearLayout base(int icon, String title, String sub) {
        LinearLayout r = ui.row();
        r.setMinimumHeight(ui.dp(60));
        r.setPadding(ui.dp(18), ui.dp(12), ui.dp(16), ui.dp(12));
        r.addView(ui.icon(icon, ui.tint, 22));
        LinearLayout w = ui.column();
        w.addView(ui.text(title, 16, ui.text, true));
        if (sub != null) w.addView(ui.text(sub, 13.5f, ui.muted, false), ui.below(3));
        LinearLayout.LayoutParams p = ui.fill();
        p.leftMargin = ui.dp(16);
        p.rightMargin = ui.dp(10);
        r.addView(w, p);
        return r;
    }

    private View macSwitch(LinearLayout g, int icon, String title, String sub, String key, boolean unset) {
        return toggle(g, icon, title, sub, () -> Mac.on(app, key, unset), on -> Mac.change(app, key, on));
    }

    private View toggle(LinearLayout g, int icon, String title, String sub, BooleanSupplier get, Consumer<Boolean> set) {
        LinearLayout r = base(icon, title, sub);
        Knob s = new Knob(app, ui);         // the whole row is the target
        s.set(get.getAsBoolean());
        r.addView(s, ui.size(48, 28));
        r.setBackground(ui.press(0, 0));
        r.setClickable(true);
        r.setFocusable(true);
        r.setOnClickListener(v -> { set.accept(!s.on()); s.set(get.getAsBoolean()); });
        r.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View h, android.view.accessibility.AccessibilityNodeInfo i) {
                super.onInitializeAccessibilityNodeInfo(h, i);
                i.setClassName("android.widget.Switch");
                i.setCheckable(true);
                i.setChecked(s.on());
            }
        });
        bind.add(() -> s.set(get.getAsBoolean()));
        ui.into(g, r);
        return r;
    }

    private void link(LinearLayout g, int icon, String title, Supplier<String> value, Runnable go) {
        LinearLayout r = base(icon, title, null);
        TextView v = ui.oneLine(ui.text(value.get(), 14.5f, ui.muted, false));
        v.setMaxWidth(ui.dp(150));
        r.addView(v);
        LinearLayout.LayoutParams p = ui.size(18, 18);
        p.leftMargin = ui.dp(6);
        r.addView(ui.icon(R.drawable.i_next, ui.muted, 18), p);
        r.setBackground(ui.press(0, 0));
        ui.action(r, go);
        bind.add(() -> Ui.put(v, value.get()));
        ui.into(g, r);
    }

    private String tone() { String t = Mac.text(app, "tone"); return t.equals("song") ? Mac.text(app, "song") : t; }

    private void volume(LinearLayout g) {
        LinearLayout r = base(R.drawable.i_volume, "Volume", null);
        SeekBar b = new SeekBar(app);
        b.setMax(100);
        b.setProgress(Mac.number(app, "vol", 50));
        b.setProgressTintList(ColorStateList.valueOf(ui.accent));
        b.setThumbTintList(ColorStateList.valueOf(ui.accent));
        b.setContentDescription("Ringtone volume");
        boolean[] held = {false};
        b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { if (user && !held[0]) Mac.change(app, "vol", Math.max(5, v)); }     // keyboard or TalkBack
            @Override public void onStartTrackingTouch(SeekBar s) { held[0] = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { held[0] = false; Mac.change(app, "vol", Math.max(5, s.getProgress())); }
        });
        r.addView(b, ui.size(170, 48));
        bind.add(() -> { int v = Mac.number(app, "vol", 50); if (!held[0] && b.getProgress() != v) b.setProgress(v); });
        ui.into(g, r);
    }

    private void askPause() {
        Calendar m = Calendar.getInstance();
        if (m.get(Calendar.HOUR_OF_DAY) >= 8) m.add(Calendar.DATE, 1);
        m.set(Calendar.HOUR_OF_DAY, 8);
        m.set(Calendar.MINUTE, 0);
        int morning = (int) Math.max(1, (m.getTimeInMillis() - System.currentTimeMillis()) / 60_000);
        int[] mins = {0, 30, 60, 240, morning};
        new AlertDialog.Builder(app, app.dialog()).setTitle("Pause alerts on the Mac")
                .setItems(new String[]{"Don't pause", "30 minutes", "1 hour", "4 hours", "Until 8 in the morning"}, (d, w) -> Mac.change(app, "pause", mins[w])).setNegativeButton("Cancel", null).show();
    }

    private View themes() {
        LinearLayout r = base(R.drawable.i_look, "Theme", null);
        LinearLayout t = ui.row();
        t.setBackground(ui.round(ui.bg, 20));
        t.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        String[] names = {"Auto", "Light", "Dark"};
        for (int i = 0; i < 3; i++) {
            int n = i;
            boolean on = Prefs.number(app, "theme") == i;
            TextView x = ui.text(names[i], 14, on ? ui.text : ui.muted, true);
            x.setGravity(Gravity.CENTER);
            x.setMinHeight(ui.dp(42));
            x.setPadding(ui.dp(14), 0, ui.dp(14), 0);
            x.setBackground(ui.press(on ? ui.raised : 0, 18));
            x.setSelected(on);
            ui.action(x, () -> { Prefs.set(app, "theme", n); app.restyle(); });
            t.addView(x);
        }
        r.addView(t);
        return r;
    }

    private View colours() {
        LinearLayout r = ui.row();
        r.setPadding(ui.dp(12), ui.dp(2), ui.dp(12), ui.dp(14));
        for (int i = 0; i < Ui.ACCENTS.length; i++) {
            int n = i;
            boolean on = Prefs.number(app, "accent") == i;
            FrameLayout f = new FrameLayout(app);
            GradientDrawable dot = ui.round(Ui.ACCENTS[i][0], 16);
            View v = new View(app);
            v.setBackground(dot);
            f.addView(v, new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.CENTER));
            if (on) f.addView(ui.icon(R.drawable.i_check, 0xFF16110F, 20), new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            f.setContentDescription(Ui.ACCENT_NAMES[i]);
            f.setSelected(on);
            f.setBackground(ui.press(0, 24));
            ui.action(f, () -> { Prefs.set(app, "accent", n); app.restyle(); });
            r.addView(f, new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        }
        return r;
    }
}
