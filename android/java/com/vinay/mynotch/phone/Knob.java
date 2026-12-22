package com.vinay.mynotch.phone;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** An on/off switch you can read at a glance. Samsung's own washes the track out to almost nothing. */
final class Knob extends View {
    private final Ui ui;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean on;
    private float at;

    Knob(Context c, Ui ui) { super(c); this.ui = ui; setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }

    boolean on() { return on; }

    void set(boolean v) {
        if (v == on) return;
        on = v;
        if (!isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) { at = v ? 1 : 0; invalidate(); return; }
        ValueAnimator a = ValueAnimator.ofFloat(at, v ? 1 : 0);
        a.setDuration(160);
        a.addUpdateListener(x -> { at = (float) x.getAnimatedValue(); invalidate(); });
        a.start();
    }

    @Override protected void onMeasure(int w, int h) { setMeasuredDimension(ui.dp(48), ui.dp(28)); }

    @Override protected void onDraw(Canvas c) {
        float h = getHeight(), r = h / 2, pad = ui.dp(3);
        p.setColor(blend(ui.dark ? 0xFF46464E : 0xFFC3C3CC, ui.accent, at));
        c.drawRoundRect(0, 0, getWidth(), h, r, r, p);
        p.setColor(0xFFFFFFFF);
        c.drawCircle(r + at * (getWidth() - h), r, r - pad, p);
    }

    private static int blend(int a, int b, float t) {
        int o = 0xFF;
        for (int s = 16; s >= 0; s -= 8) o = o << 8 | Math.round(((a >> s) & 255) + (((b >> s) & 255) - ((a >> s) & 255)) * t);
        return o;
    }
}
