package com.vinay.mynotch.phone;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/** Your Mac, as a strip of screen with its notch. The notch says what is going on, in the same slim row as the real one. */
final class MiniNotch extends View {
    static final int NONE = 0, GOOD = 1, WAIT = 2, CALL = 3;

    private final Ui ui;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG), big = new TextPaint(Paint.ANTI_ALIAS_FLAG), sub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path(), notch = new Path();
    private final RectF box = new RectF();
    private String left = "", right = "", title = "", line = "";
    private int light = NONE;
    private float progress = -1, wide, target;
    private boolean awake;
    private ValueAnimator anim;
    private final boolean titled;

    MiniNotch(Context c, Ui ui, boolean titled) {
        super(c);
        this.ui = ui;
        this.titled = titled;
        for (TextPaint t : new TextPaint[]{small, sub, big}) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        small.setTextSize(sp(12.5f));
        sub.setTextSize(sp(14));
        big.setTextSize(sp(25));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private float sp(float v) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics()); }

    @Override protected void onMeasure(int w, int h) {
        float text = titled ? sp(25) * 1.2f + sp(14) * 1.5f : 0;
        setMeasuredDimension(MeasureSpec.getSize(w), Math.round((titled ? ui.dp(98) : ui.dp(92)) + text));
    }

    /** progress < 0 = no bar. */
    void say(String title, String line, String left, String right, int light, float progress, boolean awake) {
        if (title.equals(this.title) && line.equals(this.line) && left.equals(this.left) && right.equals(this.right) && light == this.light && progress == this.progress && awake == this.awake) return;
        this.title = title; this.line = line; this.left = left; this.right = right; this.light = light; this.progress = progress; this.awake = awake;
        setContentDescription((title + ". " + line + ". " + left + " " + right).trim());
        aim();
        invalidate();
    }

    private float edge() { return ui.dp(titled ? 14 : 12); }

    private void aim() {
        if (getWidth() == 0) return;
        float cam = ui.dp(64), need = left.isEmpty() && right.isEmpty() ? cam * 1.5f
                : cam + 2 * (Math.max(small.measureText(left) + (light == NONE ? 0 : ui.dp(13)), small.measureText(right)) + ui.dp(26));
        float to = Math.min(getWidth() - 2 * edge(), need);
        if (Math.abs(to - target) < 1) return;
        target = to;
        if (anim != null) anim.cancel();
        if (wide == 0) { wide = to; return; }
        anim = ValueAnimator.ofFloat(wide, to);
        anim.setDuration(420);
        anim.setInterpolator(new OvershootInterpolator(1.1f));
        anim.addUpdateListener(a -> { wide = (float) a.getAnimatedValue(); invalidate(); });
        anim.start();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        clip.reset();
        clip.addRoundRect(0, 0, w, h, ui.dp(28), ui.dp(28), Path.Direction.CW);
        target = 0; wide = 0;
        aim();
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        c.save();
        c.clipPath(clip);
        // Wallpaper
        p.setShader(new LinearGradient(0, 0, w, h, ui.palette[3], ui.palette[4], Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.86f, h * 0.05f, w * 0.62f, (ui.palette[4] & 0xFFFFFF) | 0xCC000000, ui.palette[4] & 0xFFFFFF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, h * 0.35f, 0, h, 0, titled ? 0x99000000 : 0, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        if (!awake) { p.setColor(0x80000000); c.drawRect(0, 0, w, h, p); }

        // Notch, hanging from the top edge like the real one
        float nh = ui.dp(36), flare = ui.dp(7), r = ui.dp(14), x0 = (w - wide) / 2, x1 = (w + wide) / 2;
        notch.reset();
        notch.moveTo(x0 - flare, 0);
        notch.quadTo(x0, 0, x0, flare);
        notch.lineTo(x0, nh - r);
        notch.quadTo(x0, nh, x0 + r, nh);
        notch.lineTo(x1 - r, nh);
        notch.quadTo(x1, nh, x1, nh - r);
        notch.lineTo(x1, flare);
        notch.quadTo(x1, 0, x1 + flare, 0);
        notch.close();
        p.setColor(0xFF000000);
        c.drawPath(notch, p);
        p.setColor(0xFF15161B);
        c.drawCircle(w / 2, nh * 0.42f, ui.dp(4.5f), p);
        p.setColor(0xFF23304A);
        c.drawCircle(w / 2, nh * 0.42f, ui.dp(2), p);
        if (progress >= 0) {
            box.set(x0 + r, nh - ui.dp(4.5f), x1 - r, nh - ui.dp(2));
            p.setColor(0x33FFFFFF);
            c.drawRoundRect(box, ui.dp(2), ui.dp(2), p);
            box.right = box.left + box.width() * Math.min(1, progress);
            p.setColor(ui.palette[1]);
            c.drawRoundRect(box, ui.dp(2), ui.dp(2), p);
        }
        float room = (wide - ui.dp(64)) / 2 - ui.dp(16), base = nh / 2 - (small.ascent() + small.descent()) / 2 - (progress >= 0 ? ui.dp(1.5f) : 0);
        if (room > ui.dp(18)) {
            float x = x0 + ui.dp(13);
            if (light != NONE) {
                p.setColor(light == WAIT ? 0xFFF0B24A : 0xFF45D377);
                c.drawCircle(x + ui.dp(3.5f), nh / 2 - (progress >= 0 ? ui.dp(1.5f) : 0), ui.dp(3.5f), p);
                x += ui.dp(12);
            }
            small.setColor(0xFFFFFFFF);
            small.setTextAlign(Paint.Align.LEFT);
            c.drawText(TextUtils.ellipsize(left, small, room - (light == NONE ? 0 : ui.dp(12)), TextUtils.TruncateAt.MIDDLE).toString(), x, base, small);
            small.setColor(0xFFC9C9D0);
            small.setTextAlign(Paint.Align.RIGHT);
            c.drawText(TextUtils.ellipsize(right, small, room, TextUtils.TruncateAt.END).toString(), x1 - ui.dp(13), base, small);
        }

        if (titled) {
            float pad = ui.dp(20), y = h - ui.dp(18);
            sub.setColor(0xF2FFFFFF);
            big.setColor(0xFFFFFFFF);
            c.drawText(TextUtils.ellipsize(line, sub, w - 2 * pad, TextUtils.TruncateAt.END).toString(), pad, y, sub);
            c.drawText(TextUtils.ellipsize(title, big, w - 2 * pad, TextUtils.TruncateAt.END).toString(), pad, y - sp(14) * 1.55f, big);
        }
        c.restore();
    }
}
