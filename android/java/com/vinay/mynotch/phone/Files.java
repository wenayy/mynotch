package com.vinay.mynotch.phone;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What came, what went, and the Mac's Shelf to pick from. */
final class Files extends Page {
    private static final String[] NAMES = {"Received", "Sent", "On the Mac"};
    private final TextView[] chips = new TextView[3];
    private final LinearLayout list, clear;
    private int which, drawn = -1, asked;
    private String shelf, shelfProblem;         // null until answered

    Files(MainActivity app, int which) {
        super(app);
        this.which = which;
        title("Files", false);
        LinearLayout tabs = ui.row();
        tabs.setBackground(ui.round(ui.surface, 24));
        tabs.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        for (int i = 0; i < 3; i++) {
            int n = i;
            chips[i] = ui.text(NAMES[i], 14.5f, ui.muted, true);
            chips[i].setGravity(Gravity.CENTER);
            chips[i].setMinHeight(ui.dp(44));
            ui.action(chips[i], () -> pick(n));
            tabs.addView(chips[i], ui.fill());
        }
        body.addView(tabs, ui.below(8));
        list = ui.group();
        body.addView(list, ui.below(12));
        clear = ui.row();
        clear.setGravity(Gravity.CENTER);
        TextView c = ui.text("Clear this list", 14.5f, ui.muted, true);
        c.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16));
        ui.action(c, () -> Transfers.clear(app, this.which == 1));
        clear.addView(c);
        body.addView(clear, ui.below(4));
        pick(which);
    }

    private void pick(int n) {
        which = n;
        for (int i = 0; i < 3; i++) {
            chips[i].setBackground(ui.press(i == n ? ui.raised : 0, 20));
            chips[i].setTextColor(i == n ? ui.text : ui.muted);
            chips[i].setSelected(i == n);
        }
        drawn = -1;
        if (n == 2) { shelf = shelfProblem = null; load(); }
        refresh();
    }

    @Override void shown() { if (which == 2) load(); }

    @Override void refresh() {
        if (which == 2 && ++asked % 14 == 0) load();         // about every four seconds
        if (drawn != Transfers.version) { drawn = Transfers.version; draw(); }
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i) instanceof FileRow) ((FileRow) list.getChildAt(i)).refresh();
    }

    private void draw() {
        Ui.clear(list);
        List<Transfers.Item> all = Transfers.all(app), mine = new ArrayList<>();
        for (Transfers.Item t : all) if (t.out == (which == 1)) mine.add(t);
        Ui.show(clear, which != 2 && !mine.isEmpty());
        if (which == 2) { drawShelf(all); return; }
        if (mine.isEmpty()) {
            if (which == 0) empty(R.drawable.i_down, "Nothing from your Mac yet", "On the Mac, drag a file onto the notch and drop it on Phone. It lands in Downloads, in the MyNotch folder.");
            else empty(R.drawable.i_up, "Nothing sent yet", "Use Photos or Files on the Home tab, or tap Share in any app and pick MyNotch.");
            return;
        }
        for (Transfers.Item t : mine) ui.into(list, new FileRow(app, t));
    }

    private void empty(int icon, String title, String text) {
        LinearLayout e = ui.column();
        e.setGravity(Gravity.CENTER_HORIZONTAL);
        e.setPadding(ui.dp(28), ui.dp(40), ui.dp(28), ui.dp(44));
        e.addView(ui.icon(icon, ui.tint, 30));
        TextView a = ui.text(title, 17, ui.text, true), b = ui.text(text, 14.5f, ui.muted, false);
        a.setGravity(Gravity.CENTER);
        b.setGravity(Gravity.CENTER);
        e.addView(a, ui.below(14));
        e.addView(b, ui.below(6));
        ui.into(list, e);
    }

    // The Mac's Shelf

    private void load() {
        new Thread(() -> {
            String s = null, problem = null;
            try { s = Sender.get(app, "shelf"); } catch (Exception e) { problem = Sender.explain(e); }
            String a = s, b = problem;
            app.runOnUiThread(() -> { if (which == 2 && !(java.util.Objects.equals(a, shelf) && java.util.Objects.equals(b, shelfProblem))) { shelf = a; shelfProblem = b; drawn = -1; } });
        }).start();
    }

    private void drawShelf(List<Transfers.Item> all) {
        if (shelfProblem != null) { empty(R.drawable.i_laptop, "Your Mac isn't answering", shelfProblem); return; }
        if (shelf == null) { empty(R.drawable.i_laptop, "Asking your Mac", "One moment."); return; }
        try {
            JSONArray a = new JSONArray(shelf);
            if (a.length() == 0) { empty(R.drawable.i_tray, "The Shelf is empty", "Files you park in the notch on your Mac show up here, ready to download."); return; }
            for (int i = 0; i < a.length(); i++) ui.into(list, shelfRow(a.getJSONObject(i), all));
        } catch (JSONException e) { empty(R.drawable.i_laptop, "Your Mac's answer made no sense", "Update MyNotch on the Mac and try again."); }
    }

    private View shelfRow(JSONObject o, List<Transfers.Item> all) throws JSONException {
        String id = o.getString("id"), name = o.getString("name");
        long size = o.getLong("size");
        Transfers.Item have = null;
        for (Transfers.Item t : all) if (t.id.equals(id)) have = t;
        if (have != null && have.state != Transfers.FAILED && have.state != Transfers.CANCELLED) return new FileRow(app, have);
        LinearLayout r = ui.row();
        r.setMinimumHeight(ui.dp(68));
        r.setPadding(ui.dp(12), ui.dp(10), ui.dp(2), ui.dp(10));
        r.addView(FileRow.preview(ui, name, null), ui.size(44, 44));
        LinearLayout words = ui.column();
        words.addView(ui.oneLine(ui.text(name, 15.5f, ui.text, true)));
        words.addView(ui.text(have != null ? have.why : Ui.bytes(size) + ", " + Ui.ago(o.optLong("time")), 13, have != null ? ui.bad : ui.muted, false), ui.below(3));
        LinearLayout.LayoutParams p = ui.fill();
        p.leftMargin = ui.dp(12);
        r.addView(words, p);
        r.addView(ui.iconButton(R.drawable.i_down, "Download " + name, ui.tint, 0, () -> { if (!NoteService.fetch(id, name, size)) ClipActivity.say(app, "Allow notifications first, in Settings, Permissions."); }));
        return r;
    }
}
