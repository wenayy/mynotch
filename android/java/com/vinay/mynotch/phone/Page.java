package com.vinay.mynotch.phone;

import android.view.View;
import android.widget.LinearLayout;

/** One screen inside the app. Built once, then refreshed a few times a second while it's showing. */
abstract class Page {
    final MainActivity app;
    final Ui ui;
    final LinearLayout body;

    Page(MainActivity app) { this.app = app; ui = app.ui; body = ui.column(); }

    void refresh() { }
    void shown() { }
    void hidden() { }

    /** Large title; on inner pages with a way back. */
    void title(String s, boolean back) {
        LinearLayout r = ui.row();
        r.setMinimumHeight(ui.dp(56));
        if (back) {
            View b = ui.iconButton(R.drawable.i_back, "Back", ui.text, 0, app::back);
            LinearLayout.LayoutParams p = ui.size(48, 48);
            p.leftMargin = -ui.dp(12);
            r.addView(b, p);
        }
        android.widget.TextView t = ui.text(s, back ? 22 : 28, ui.text, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
        r.addView(t, ui.fill());
        body.addView(r, new LinearLayout.LayoutParams(-1, -2));
    }
}
