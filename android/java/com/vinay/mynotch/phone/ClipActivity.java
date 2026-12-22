package com.vinay.mynotch.phone;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import android.widget.Toast;
import java.util.Collections;

/** Sends what you just copied. No screen of its own: Android lets an app read the clipboard only while it's in front. */
public final class ClipActivity extends Activity {
    private boolean started;

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (!has || started) return;
        started = true;
        send(this);
        finish();
    }

    static void send(Activity a) {
        Context app = a.getApplicationContext();
        ClipData clip = a.getSystemService(ClipboardManager.class).getPrimaryClip();
        ClipData.Item item = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0);
        Uri u = item == null ? null : item.getUri();
        if (Pairing.load(a) == null) say(app, "Connect this phone to your Mac first.");
        else if (u != null && "content".equals(u.getScheme()) && (item.getText() == null || item.getText().length() == 0)) SendService.send(a, Collections.singletonList(u));
        else if (item == null || item.coerceToText(a).toString().trim().isEmpty()) say(app, "Nothing is copied on this phone.");
        else {
            String text = item.coerceToText(a).toString();
            new Thread(() -> {
                try { Sender.text(app, text); say(app, "On your Mac's clipboard"); }
                catch (Exception e) { say(app, Sender.explain(e)); }
            }).start();
        }
    }

    static void say(Context c, String s) { new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> Toast.makeText(c, s, Toast.LENGTH_SHORT).show()); }
}
