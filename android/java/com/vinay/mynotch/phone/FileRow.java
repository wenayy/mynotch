package com.vinay.mynotch.phone;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.net.Uri;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.io.File;

/** One file that went either way. */
final class FileRow extends LinearLayout {
    private final MainActivity app;
    private final Ui ui;
    private final Transfers.Item item;
    private final TextView meta;

    FileRow(MainActivity app, Transfers.Item t) {
        super(app);
        this.app = app;
        ui = app.ui;
        item = t;
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(ui.dp(68));
        setPadding(ui.dp(12), ui.dp(10), ui.dp(2), ui.dp(10));
        addView(preview(ui, t.name, Transfers.thumb(app, t.id)), ui.size(44, 44));
        LinearLayout words = ui.column();
        TextView name = ui.oneLine(ui.text(t.name, 15.5f, ui.text, true));
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        words.addView(name);
        meta = ui.text("", 13, ui.muted, false);
        words.addView(meta, ui.below(3));
        LinearLayout.LayoutParams p = ui.fill();
        p.leftMargin = ui.dp(12);
        addView(words, p);
        if (t.active() && t.out) addView(ui.iconButton(R.drawable.i_close, "Cancel " + t.name, ui.muted, 0, () -> Sender.cancel(t)));
        else if (!t.active()) { View[] m = new View[1]; m[0] = ui.iconButton(R.drawable.i_more, "More for " + t.name, ui.muted, 0, () -> menu(m[0])); addView(m[0]); }
        if (canOpen()) { setBackground(ui.press(0, 0)); ui.action(this, this::open); }
        setOnLongClickListener(v -> { if (!t.active()) menu(this); return true; });
        refresh();
    }

    private boolean canOpen() { return !item.out && item.state == Transfers.DONE && !item.uri.isEmpty(); }

    /** Picture if there is one, otherwise the file type in letters. */
    static View preview(Ui ui, String name, File thumb) {
        FrameLayout f = new FrameLayout(ui.c);
        f.setBackground(ui.round(ui.raised, 13));
        Bitmap b = thumb != null && thumb.exists() ? BitmapFactory.decodeFile(thumb.getPath()) : null;
        if (b != null) {
            ImageView i = new ImageView(ui.c);
            i.setImageBitmap(b);
            i.setScaleType(ImageView.ScaleType.CENTER_CROP);
            f.addView(i, new FrameLayout.LayoutParams(-1, -1));
            f.setOutlineProvider(new ViewOutlineProvider() { @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), ui.dp(13)); } });
            f.setClipToOutline(true);
        } else {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 && name.length() - dot <= 6 ? name.substring(dot + 1).toUpperCase(java.util.Locale.ROOT) : "";
            if (ext.isEmpty()) f.addView(ui.icon(R.drawable.i_file, ui.muted, 20), new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
            else {
                TextView t = ui.text(ext, ext.length() > 4 ? 10 : 12, ui.tint, true);
                f.addView(t, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            }
        }
        f.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return f;
    }

    void refresh() {
        String s;
        int c = ui.muted;
        switch (item.state) {
            case Transfers.WAITING: s = "Waiting"; break;
            case Transfers.MOVING: s = item.size > 0 ? Ui.bytes(item.done) + " of " + Ui.bytes(item.size) : "Preparing"; c = ui.tint; break;
            case Transfers.FAILED: s = item.why.isEmpty() ? "Not sent" : item.why; c = ui.bad; break;
            case Transfers.CANCELLED: s = "Cancelled"; break;
            default: s = (item.out ? "On your Mac" : "From your Mac") + ", " + Ui.bytes(item.size) + ", " + Ui.ago(item.time);
        }
        Ui.put(meta, s);
        if (meta.getCurrentTextColor() != c) meta.setTextColor(c);
    }

    private void menu(View at) {
        PopupMenu m = new PopupMenu(app, at, Gravity.END);
        if (canOpen()) { m.getMenu().add(Menu.NONE, 1, 0, "Open"); m.getMenu().add(Menu.NONE, 2, 1, "Share"); }
        m.getMenu().add(Menu.NONE, 3, 2, "Remove from this list");
        m.setOnMenuItemClickListener(i -> {
            if (i.getItemId() == 1) open();
            else if (i.getItemId() == 2) app.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType(type()).putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null));
            else Transfers.remove(app, item);
            return true;
        });
        m.show();
    }

    private String type() { return item.mime.isEmpty() ? "application/octet-stream" : item.mime; }

    private void open() {
        try { app.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(item.uri), type()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
        catch (ActivityNotFoundException e) { ClipActivity.say(app, "No app on this phone opens this kind of file."); }
        catch (SecurityException e) { ClipActivity.say(app, "That file was moved or deleted."); }
    }
}
