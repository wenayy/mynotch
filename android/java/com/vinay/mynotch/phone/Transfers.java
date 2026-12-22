package com.vinay.mynotch.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.util.Size;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Everything that went either way, newest first. The screens read this; Sender and Inbox write it. */
final class Transfers {
    static final int WAITING = 0, MOVING = 1, DONE = 2, FAILED = 3, CANCELLED = 4;

    static final class Item {
        final String id, name, mime;
        final boolean out;                      // to the Mac
        final long time;
        volatile long size, done;
        volatile int state;
        volatile String why = "", uri = "";
        volatile boolean cancelled;             // asked to stop

        Item(String id, String name, String mime, boolean out, long size, long time) { this.id = id; this.name = name; this.mime = mime; this.out = out; this.size = size; this.time = time; }
        boolean active() { return state == WAITING || state == MOVING; }
        int percent() { return size > 0 ? (int) Math.min(100, done * 100 / size) : 0; }
    }

    private static final int KEEP = 100;
    private static List<Item> items;
    static volatile int version;                // goes up when a list has to be redrawn (not for plain progress)

    private Transfers() { }

    private static List<Item> list(Context c) {
        if (items != null) return items;
        items = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item t = new Item(o.getString("id"), o.getString("name"), o.optString("mime"), o.getBoolean("out"), o.optLong("size"), o.getLong("time"));
                t.state = o.getInt("state");
                t.why = o.optString("why");
                t.uri = o.optString("uri");
                if (t.active()) { t.state = FAILED; t.why = "Interrupted"; }        // the app was closed meanwhile
                items.add(t);
            }
        } catch (JSONException ignored) { }
        return items;
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("transfers", Context.MODE_PRIVATE); }

    static synchronized List<Item> all(Context c) { return new ArrayList<>(list(c)); }

    static synchronized Item current(Context c) {
        Item waiting = null;
        for (Item t : list(c)) { if (t.state == MOVING) return t; if (t.state == WAITING) waiting = t; }
        return waiting;
    }

    static synchronized Item add(Context c, Item t) {
        List<Item> l = list(c);
        l.removeIf(o -> o.id.equals(t.id));
        l.add(0, t);
        while (l.size() > KEEP) { Item old = l.remove(l.size() - 1); thumb(c, old.id).delete(); }
        save(c);
        return t;
    }

    static synchronized void set(Context c, Item t, int state, String why) {
        t.state = state;
        t.why = why == null ? "" : why;
        save(c);
    }

    static synchronized void remove(Context c, Item t) { list(c).remove(t); thumb(c, t.id).delete(); save(c); }

    static synchronized void clear(Context c, boolean out) {
        list(c).removeIf(t -> { boolean go = t.out == out && !t.active(); if (go) thumb(c, t.id).delete(); return go; });
        save(c);
    }

    private static void save(Context c) {
        version++;
        JSONArray a = new JSONArray();
        try {
            for (Item t : items) a.put(new JSONObject().put("id", t.id).put("name", t.name).put("mime", t.mime).put("out", t.out).put("size", t.size)
                    .put("time", t.time).put("state", t.state).put("why", t.why).put("uri", t.uri));
        } catch (JSONException ignored) { }
        prefs(c).edit().putString("list", a.toString()).apply();
    }

    // Small previews are kept: a shared photo may not be readable any more once it was sent.

    static File thumb(Context c, String id) { return new File(c.getCacheDir(), "thumb-" + id.replaceAll("[^A-Za-z0-9-]", "_")); }

    static void makeThumb(Context c, Item t, Uri u) {
        if (Build.VERSION.SDK_INT < 29 || t.mime == null || !(t.mime.startsWith("image/") || t.mime.startsWith("video/"))) return;
        try {
            Bitmap b = c.getContentResolver().loadThumbnail(u, new Size(192, 192), null);
            try (FileOutputStream o = new FileOutputStream(thumb(c, t.id))) { b.compress(Bitmap.CompressFormat.JPEG, 82, o); }
            version++;
        } catch (IOException | RuntimeException ignored) { }
    }
}
