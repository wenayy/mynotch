package com.vinay.mynotch.phone;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.provider.MediaStore;
import android.widget.LinearLayout;

/** Before there is a Mac. */
final class Connect extends Page {
    Connect(MainActivity app) {
        super(app);
        MiniNotch m = new MiniNotch(app, ui, false);
        m.say("Your Mac", "Not connected yet", "Hello", "MyNotch", MiniNotch.NONE, -1, true);
        body.addView(m, new LinearLayout.LayoutParams(-1, -2));
        body.addView(ui.text("Your phone, in your Mac's notch", 28, ui.text, true), ui.below(28));
        body.addView(ui.text("Calls, messages, files and text, both ways. One code connects everything.", 16, ui.muted, false), ui.below(10));
        LinearLayout g = ui.group();
        step(g, "1", "On the Mac, hover the notch and open the Phone tab.");
        step(g, "2", "Scan the code there with this phone's camera.");
        step(g, "3", "Tap Connect.");
        body.addView(g, ui.below(26));
        body.addView(ui.button("Open the camera", true, () -> {
            try { app.startActivity(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)); } catch (ActivityNotFoundException | SecurityException e) { ClipActivity.say(app, "Open your camera app and scan the code."); }
        }), ui.below(16));
    }

    private void step(LinearLayout g, String n, String s) {
        LinearLayout r = ui.row();
        r.setMinimumHeight(ui.dp(60));
        r.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12));
        r.addView(ui.text(n, 17, ui.tint, true), ui.size(22, -2));
        LinearLayout.LayoutParams p = ui.fill();
        p.leftMargin = ui.dp(16);
        r.addView(ui.text(s, 16, ui.text, false), p);
        ui.into(g, r);
    }
}
