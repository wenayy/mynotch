package com.vinay.mynotch.phone;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colours, type and the few building blocks every screen is made of. */
final class Ui {
    /** fill, its text colour on dark, on light, and the two wallpaper colours of the little Mac. */
    static final int[][] ACCENTS = {
            {0xFFD97757, 0xFFEC9C7E, 0xFFA3452A, 0xFF8E3B22, 0xFFE39A6B},
            {0xFF5B9DF5, 0xFF8AB9FA, 0xFF1F5FBF, 0xFF1D3F86, 0xFF5FB0E8},
            {0xFF4FB878, 0xFF7CD19C, 0xFF1F7A45, 0xFF14553C, 0xFF74C28A},
            {0xFF9D86F0, 0xFFB9A8F7, 0xFF5F43C4, 0xFF3C2A8C, 0xFFB08BE8},
            {0xFFE87CA6, 0xFFF2A3C1, 0xFFB03468, 0xFF7E2350, 0xFFEE9AA8},
            {0xFFE5A93C, 0xFFF0C266, 0xFF8A5C00, 0xFF7A4A10, 0xFFEBC163}};
    static final String[] ACCENT_NAMES = {"Coral", "Blue", "Green", "Violet", "Pink", "Amber"};

    final Context c;
    final boolean dark;
    final int bg, surface, raised, line, text, muted, accent, tint, good, bad;
    final int[] palette;
    private final float density;

    Ui(Context c) {
        this.c = c;
        density = c.getResources().getDisplayMetrics().density;
        int theme = Prefs.number(c, "theme");       // 0 system, 1 light, 2 dark
        dark = theme == 0 ? (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES : theme == 2;
        palette = ACCENTS[Math.min(ACCENTS.length - 1, Math.max(0, Prefs.number(c, "accent")))];
        bg = dark ? 0xFF000000 : 0xFFF3F3F6;
        surface = dark ? 0xFF18181B : 0xFFFFFFFF;
        raised = dark ? 0xFF2A2A2F : 0xFFEBEBEF;
        line = dark ? 0xFF29292E : 0xFFE6E6EB;
        text = dark ? 0xFFF6F6F8 : 0xFF131316;
        muted = dark ? 0xFFA6A6AE : 0xFF5C5C65;
        accent = palette[0];
        tint = dark ? palette[1] : palette[2];
        good = dark ? 0xFF5FD48A : 0xFF1B7A43;
        bad = dark ? 0xFFFF8A80 : 0xFFB3261E;
    }

    int dp(float v) { return Math.round(v * density); }

    GradientDrawable round(int color, float radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }

    /** A shape that answers to touch. */
    Drawable press(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x26FFFFFF : 0x1A000000), color == 0 ? null : round(color, radius), round(0xFFFFFFFF, radius));
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(0, 1.18f);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    TextView oneLine(TextView t) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); return t; }

    ImageView icon(int res, int color, int size) {
        ImageView i = new ImageView(c);
        i.setImageResource(res);
        i.setImageTintList(ColorStateList.valueOf(color));
        i.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return i;
    }

    LinearLayout column() { LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row() { LinearLayout l = new LinearLayout(c); l.setGravity(Gravity.CENTER_VERTICAL); return l; }

    LinearLayout.LayoutParams size(int w, int h) { return new LinearLayout.LayoutParams(w < 0 ? w : dp(w), h < 0 ? h : dp(h)); }
    LinearLayout.LayoutParams fill() { return new LinearLayout.LayoutParams(0, -2, 1); }
    LinearLayout.LayoutParams below(int top) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(top); return p; }

    TextView button(String s, boolean prominent, Runnable go) {
        TextView b = text(s, 15, prominent ? 0xFF16110F : text, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(20), 0, dp(20), 0);
        b.setMinHeight(dp(48));
        b.setBackground(press(prominent ? accent : raised, 24));
        action(b, go);
        return b;
    }

    /** Round, icon only; the label is for TalkBack. */
    FrameLayout iconButton(int res, String label, int color, int back, Runnable go) {
        FrameLayout f = new FrameLayout(c);
        f.addView(icon(res, color, 22), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        f.setBackground(press(back, 24));
        f.setContentDescription(label);
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        action(f, go);
        return f;
    }

    void action(View v, Runnable go) {
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnClickListener(x -> go.run());
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View h, android.view.accessibility.AccessibilityNodeInfo i) {
                super.onInitializeAccessibilityNodeInfo(h, i);
                i.setClassName("android.widget.Button");
            }
        });
    }

    TextView heading(String s) {
        TextView t = text(s, 15, muted, true);
        t.setPadding(dp(6), 0, dp(6), 0);
        if (android.os.Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
        LinearLayout.LayoutParams p = below(28);
        p.bottomMargin = dp(10);
        t.setLayoutParams(p);
        return t;
    }

    /** Rows on one surface, a hairline between them that starts where the text does. */
    LinearLayout group() {
        LinearLayout g = column();
        g.setBackground(round(surface, 24));
        g.setClipToOutline(true);
        return g;
    }

    void into(LinearLayout group, View row) {
        if (group.getChildCount() > 0) {
            View l = new View(c);
            l.setBackgroundColor(line);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.7f)));
            p.leftMargin = dp(56);
            p.rightMargin = dp(18);
            group.addView(l, p);
        }
        group.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    static void show(View v, boolean on) { int want = on ? View.VISIBLE : View.GONE; if (v.getVisibility() != want) v.setVisibility(want); }
    static void put(TextView t, String s) { if (!TextUtils.equals(t.getText(), s)) t.setText(s); }
    static void clear(ViewGroup g) { g.removeAllViews(); }

    static String bytes(long n) {
        if (n >= 1_000_000_000) return String.format(java.util.Locale.US, "%.1f GB", n / 1e9);
        if (n >= 1_000_000) return String.format(java.util.Locale.US, n >= 100_000_000 ? "%.0f MB" : "%.1f MB", n / 1e6);
        return Math.max(1, Math.round(n / 1e3)) + " KB";
    }

    static String ago(long t) {
        long s = Math.max(0, System.currentTimeMillis() - t) / 1000;
        if (s < 60) return "Just now";
        if (s < 3600) return s / 60 + " min ago";
        if (s < 86400) return s / 3600 + " h ago";
        return android.text.format.DateFormat.format("d MMM", t).toString();
    }
}
