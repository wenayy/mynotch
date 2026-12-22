package com.vinay.mynotch.phone;

import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.json.JSONObject;

/** What each app may do in the notch. */
final class Apps extends Page {
    private static final String[] RULES = {"auto", "alert", "quiet", "off"};
    private static final String[] NAMES = {"Important ones", "All of them", "None, just list", "Blocked"};
    private static final String[] LONG = {"Important ones\nMessages, missed calls and reminders pop up on the Mac", "All of them\nEverything from this app pops up", "None, just list\nNothing pops up, but it's in the Mac's Phone tab", "Blocked\nNothing from this app leaves the phone"};
    private final LinearLayout list = ui.group();
    private final EditText find;
    private int drawn = -1;

    Apps(MainActivity app) {
        super(app);
        title("Apps", true);
        LinearLayout s = ui.row();
        s.setBackground(ui.round(ui.surface, 24));
        s.setPadding(ui.dp(18), 0, ui.dp(18), 0);
        s.addView(ui.icon(R.drawable.i_search, ui.muted, 20));
        find = new EditText(app);
        find.setBackground(null);
        find.setHint("Search");
        find.setHintTextColor(ui.muted);
        find.setTextColor(ui.text);
        find.setTextSize(16);
        find.setSingleLine(true);
        find.setPadding(ui.dp(14), 0, 0, 0);
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { drawn = -1; refresh(); }
            @Override public void afterTextChanged(Editable e) { }
        });
        s.addView(find, new LinearLayout.LayoutParams(0, ui.dp(50), 1));
        body.addView(s, ui.below(4));
        body.addView(list, ui.below(12));
    }

    @Override void refresh() {
        if (drawn == Mac.version) return;
        drawn = Mac.version;
        Ui.clear(list);
        JSONObject apps = Mac.map(app, "apps"), rules = Mac.map(app, "rules");
        String want = find.getText().toString().trim().toLowerCase();
        List<String[]> l = new ArrayList<>();
        for (Iterator<String> i = apps.keys(); i.hasNext(); ) { String p = i.next(), n = apps.optString(p); if (n.toLowerCase().contains(want)) l.add(new String[]{p, n}); }
        l.sort((a, b) -> a[1].compareToIgnoreCase(b[1]));
        for (String[] a : l) row(a[0], a[1], rules.optString(a[0], "auto"));
        if (l.isEmpty()) {
            TextView t = ui.text(want.isEmpty() ? "Each app shows up here after its first notification." : "No app called \"" + find.getText() + "\" has sent a notification yet.", 14.5f, ui.muted, false);
            t.setPadding(ui.dp(18), ui.dp(22), ui.dp(18), ui.dp(22));
            ui.into(list, t);
        }
    }

    private void row(String pkg, String name, String rule) {
        LinearLayout r = ui.row();
        r.setMinimumHeight(ui.dp(62));
        r.setPadding(ui.dp(14), 0, ui.dp(18), 0);
        ImageView i = new ImageView(app);
        try { i.setImageDrawable(app.getPackageManager().getApplicationIcon(pkg)); } catch (PackageManager.NameNotFoundException e) { i.setImageResource(R.drawable.i_apps); i.setColorFilter(ui.muted); i.setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5)); }
        r.addView(i, ui.size(34, 34));
        LinearLayout.LayoutParams p = ui.fill();
        p.leftMargin = ui.dp(14);
        p.rightMargin = ui.dp(10);
        r.addView(ui.oneLine(ui.text(name, 16, ui.text, true)), p);
        int at = java.util.Arrays.asList(RULES).indexOf(rule);
        r.addView(ui.text(NAMES[Math.max(0, at)], 14, at > 0 ? ui.tint : ui.muted, at > 0));
        r.setBackground(ui.press(0, 0));
        ui.action(r, () -> new AlertDialog.Builder(app, app.dialog()).setTitle(name).setSingleChoiceItems(LONG, Math.max(0, at), (d, w) -> {
            if (Link.status == Link.Status.CONNECTED || w == 3) Mac.rule(app, pkg, RULES[w]); else ClipActivity.say(app, "Your Mac isn't reachable right now.");
            d.dismiss();
        }).setNegativeButton("Cancel", null).show());
        ui.into(list, r);
    }
}
