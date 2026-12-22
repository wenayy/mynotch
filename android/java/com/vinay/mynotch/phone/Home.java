package com.vinay.mynotch.phone;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** The Mac at a glance, and everything you'd want to send it. */
final class Home extends Page {
    private final MiniNotch mac;
    private final LinearLayout setup, recent, recentBox;
    private final TextView setupText, ringLabel;
    private final EditText note;
    private int drawn = -1;

    Home(MainActivity app) {
        super(app);
        mac = new MiniNotch(app, ui, true);
        body.addView(mac, new LinearLayout.LayoutParams(-1, -2));

        setup = ui.row();
        setup.setBackground(ui.press(ui.surface, 24));
        setup.setPadding(ui.dp(18), ui.dp(16), ui.dp(12), ui.dp(16));
        LinearLayout words = ui.column();
        words.addView(ui.text("Finish setting up", 16, ui.text, true));
        setupText = ui.text("", 14, ui.muted, false);
        words.addView(setupText, ui.below(3));
        setup.addView(words, ui.fill());
        setup.addView(ui.icon(R.drawable.i_next, ui.muted, 20));
        ui.action(setup, () -> app.push(new Permissions(app)));
        body.addView(setup, ui.below(12));

        LinearLayout top = ui.row(), low = ui.row();
        tile(top, R.drawable.i_photo, "Photos and videos", "Pick and send", app::pickPhotos, true);
        tile(top, R.drawable.i_file, "Files", "PDFs, anything", app::pickFiles, false);
        tile(low, R.drawable.i_paste, "Paste to Mac", "What you copied", () -> ClipActivity.send(app), true);
        tile(low, R.drawable.i_copy, "Copy from Mac", "Its clipboard", this::copyFromMac, false);
        body.addView(top, ui.below(12));
        body.addView(low, ui.below(10));

        // Something typed here is ready to paste on the Mac.
        LinearLayout box = ui.row();
        box.setBackground(ui.round(ui.surface, 24));
        box.setPadding(ui.dp(18), ui.dp(4), ui.dp(4), ui.dp(4));
        note = new EditText(app);
        note.setBackground(null);
        note.setPadding(0, ui.dp(10), ui.dp(8), ui.dp(10));
        note.setHint("Type or paste for your Mac");
        note.setHintTextColor(ui.muted);
        note.setTextColor(ui.text);
        note.setTextSize(16);
        note.setMaxLines(5);
        note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        note.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        box.addView(note, ui.fill());
        View send = ui.iconButton(R.drawable.i_up, "Send to your Mac", 0xFF16110F, ui.accent, this::sendNote);
        LinearLayout.LayoutParams sp = ui.size(48, 48);
        sp.gravity = Gravity.BOTTOM;
        box.addView(send, sp);
        body.addView(box, ui.below(10));

        LinearLayout ring = ui.row();
        ring.setBackground(ui.press(ui.surface, 24));
        ring.setPadding(ui.dp(18), 0, ui.dp(16), 0);
        ring.setMinimumHeight(ui.dp(56));
        ring.addView(ui.icon(R.drawable.i_find, ui.tint, 22));
        ringLabel = ui.text("Find my Mac", 16, ui.text, true);
        LinearLayout.LayoutParams rp = ui.fill();
        rp.leftMargin = ui.dp(14);
        ring.addView(ringLabel, rp);
        ui.action(ring, app::ringMac);
        body.addView(ring, ui.below(10));

        recentBox = ui.column();
        LinearLayout head = ui.row();
        head.addView(ui.text("Recent", 15, ui.muted, true), ui.fill());
        TextView all = ui.text("See all", 15, ui.tint, true);
        all.setPadding(ui.dp(12), ui.dp(14), ui.dp(6), ui.dp(14));
        ui.action(all, () -> app.tab(1));
        head.addView(all);
        head.setPadding(ui.dp(6), 0, 0, 0);
        recentBox.addView(head, ui.below(14));
        recent = ui.group();
        recentBox.addView(recent, new LinearLayout.LayoutParams(-1, -2));
        body.addView(recentBox, new LinearLayout.LayoutParams(-1, -2));
    }

    private void tile(LinearLayout row, int icon, String title, String sub, Runnable go, boolean first) {
        LinearLayout t = ui.column();
        t.setPadding(ui.dp(16), ui.dp(16), ui.dp(12), ui.dp(15));
        t.setBackground(ui.press(ui.surface, 24));
        FrameLayout chip = new FrameLayout(app);
        chip.setBackground(ui.round((ui.accent & 0xFFFFFF) | (ui.dark ? 0x2E000000 : 0x26000000), 14));
        chip.addView(ui.icon(icon, ui.tint, 22), new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
        t.addView(chip, ui.size(42, 42));
        TextView name = ui.text(title, 15.5f, ui.text, true);
        t.addView(name, ui.below(14));
        t.addView(ui.text(sub, 13, ui.muted, false), ui.below(3));
        t.setContentDescription(title + ". " + sub);
        ui.action(t, go);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
        if (!first) p.leftMargin = ui.dp(10);
        row.addView(t, p);
    }

    private void sendNote() {
        String s = note.getText().toString();
        if (s.trim().isEmpty()) { note.requestFocus(); app.getSystemService(InputMethodManager.class).showSoftInput(note, 0); return; }
        android.content.Context c = app.getApplicationContext();
        new Thread(() -> {
            try {
                Sender.text(c, s);
                app.runOnUiThread(() -> { if (note.getText().toString().equals(s)) note.setText(""); });
                ClipActivity.say(c, "On your Mac's clipboard");
            } catch (Exception e) { ClipActivity.say(c, Sender.explain(e)); }      // what you typed stays
        }).start();
        app.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(note.getWindowToken(), 0);
    }

    private void copyFromMac() {
        android.content.Context c = app.getApplicationContext();
        new Thread(() -> {
            try {
                String s = Sender.get(c, "clipboard");
                app.runOnUiThread(() -> {
                    if (s.trim().isEmpty()) { ClipActivity.say(c, "There's no text on your Mac's clipboard."); return; }
                    if (s.length() > 200_000) { ClipActivity.say(c, "That's too much text for this phone's clipboard."); return; }
                    app.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("From your Mac", s));
                    ClipActivity.say(c, "Copied: " + (s.length() > 60 ? s.substring(0, 60).trim() + "…" : s.trim()));
                });
            } catch (Exception e) { ClipActivity.say(c, Sender.explain(e)); }
        }).start();
    }

    @Override void refresh() {
        say(app, mac);
        int left = Permissions.missing(app);
        Ui.show(setup, left > 0);
        Ui.put(setupText, left == 1 ? "1 permission left" : left + " permissions left");
        Ui.put(ringLabel, Mac.ringing ? "Stop the sound" : "Find my Mac");
        List<Transfers.Item> all = Transfers.all(app);
        if (drawn != Transfers.version) {
            drawn = Transfers.version;
            Ui.clear(recent);
            for (int i = 0; i < Math.min(3, all.size()); i++) ui.into(recent, new FileRow(app, all.get(i)));
            Ui.show(recentBox, !all.isEmpty());
        }
        for (int i = 0; i < recent.getChildCount(); i++) if (recent.getChildAt(i) instanceof FileRow) ((FileRow) recent.getChildAt(i)).refresh();
    }

    /** What the little Mac shows. A call beats a file, a file beats being idle. */
    static void say(android.content.Context c, MiniNotch m) {
        boolean on = Link.status == Link.Status.CONNECTED;
        String name = Link.macName.isEmpty() ? Pairing.prefs(c).getString("macName", "Your Mac") : Link.macName;
        String line = on ? "Connected" : Link.status == Link.Status.REJECTED ? "Your Mac doesn't know this phone. Scan its code again" : !Permissions.notes(c) ? "Allow notifications to connect" : NoteService.live == null ? "Android is restarting the link" : "Looking for it on this phone's hotspot or Wi-Fi";
        JSONObject call = NoteService.call();
        Transfers.Item t = Transfers.current(c);
        long pause = Mac.pausedUntil(c);
        try {
            if (on && call != null) { m.say(name, line, call.getString("name").isEmpty() ? "Call" : call.getString("name"), call.getString("state").equals("ringing") ? "Calling" : "On call", MiniNotch.GOOD, -1, true); return; }
        } catch (JSONException ignored) { }
        if (t != null) m.say(name, line, t.name, t.state == Transfers.WAITING ? "Waiting" : t.percent() + "%", MiniNotch.NONE, t.size > 0 ? t.done / (float) t.size : 0, on);
        else if (!on) m.say(name, line, Link.status == Link.Status.REJECTED ? "Not linked" : "Looking", "", MiniNotch.WAIT, -1, false);
        else if (pause > 0) m.say(name, line, "Alerts off", "Until " + android.text.format.DateFormat.getTimeFormat(c).format(pause), MiniNotch.WAIT, -1, true);
        else m.say(name, line, "Linked", "", MiniNotch.GOOD, -1, true);
    }
}
