package com.vinay.mynotch.phone;

import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;

/** The Mac's ringtones. Tap one and the Mac plays it for a moment. */
final class Tones extends Page {
    private final LinearLayout list = ui.group();
    private int drawn = -1;

    Tones(MainActivity app) {
        super(app);
        title("Ringtone", true);
        TextView t = ui.text("Tap one to hear it on the Mac. To ring with a song, choose it on the Mac: Settings, Phone.", 14.5f, ui.muted, false);
        t.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        body.addView(t, ui.below(4));
        body.addView(list, ui.below(16));
    }

    @Override void refresh() {
        if (drawn == Mac.version) return;
        drawn = Mac.version;
        Ui.clear(list);
        String now = Mac.text(app, "tone"), song = Mac.text(app, "song");
        if (!song.isEmpty()) row("song", song, now);
        JSONArray a = Mac.tones(app);
        for (int i = 0; i < a.length(); i++) row(a.optString(i), a.optString(i), now);
    }

    private void row(String id, String name, String now) {
        LinearLayout r = ui.row();
        r.setMinimumHeight(ui.dp(54));
        r.setPadding(ui.dp(18), 0, ui.dp(18), 0);
        boolean on = id.equals(now);
        r.addView(on ? ui.icon(R.drawable.i_check, ui.tint, 22) : new android.view.View(app), ui.size(22, 22));
        LinearLayout.LayoutParams p = ui.fill();
        p.leftMargin = ui.dp(16);
        r.addView(ui.oneLine(ui.text(name, 16, on ? ui.tint : ui.text, on)), p);
        r.setBackground(ui.press(0, 0));
        r.setSelected(on);
        ui.action(r, () -> {
            if (Link.status == Link.Status.CONNECTED) Mac.change(app, "tone", id); else ClipActivity.say(app, "Your Mac isn't reachable right now.");
        });
        ui.into(list, r);
    }
}
