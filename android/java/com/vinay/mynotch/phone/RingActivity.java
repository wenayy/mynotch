package com.vinay.mynotch.phone;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;
import java.lang.ref.WeakReference;

/** Full screen while the Mac rings this phone. Tap anywhere to stop. */
public final class RingActivity extends Activity {
    private static WeakReference<RingActivity> open = new WeakReference<>(null);

    static void close() { RingActivity a = open.get(); if (a != null) a.finish(); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        open = new WeakReference<>(this);
        if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        TextView t = new TextView(this);
        t.setText("Your Mac is looking for this phone\n\nTap to stop");
        t.setTextSize(26);
        t.setTextColor(0xFF000000);
        t.setBackgroundColor(0xFFD97757);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(v -> { NoteService s = NoteService.live; if (s != null && s.finder != null) s.finder.found(); finish(); });
        setContentView(t);
    }
}
