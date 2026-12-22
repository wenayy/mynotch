package com.vinay.mynotch.phone;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

/** "New screenshots go to the Mac". Only what appears after it was switched on, and only from a Screenshots folder. */
final class Shots extends ContentObserver {
    private static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable look = () -> Sender.worker.execute(this::check);
    private long last = -1;
    private boolean watching;

    Shots(Context c) { super(new Handler(Looper.getMainLooper())); ctx = c; }

    static boolean allowed(Context c) {
        return c.checkSelfPermission(Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES : Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Call when the setting or the permission may have changed. */
    void update() {
        boolean want = Build.VERSION.SDK_INT >= 29 && Prefs.on(ctx, "shots", false) && allowed(ctx);
        if (want == watching) return;
        watching = want;
        if (!want) { ctx.getContentResolver().unregisterContentObserver(this); return; }
        last = newest();
        ctx.getContentResolver().registerContentObserver(IMAGES, true, this);
    }

    /** The Mac is back: send what was taken meanwhile. */
    void catchUp() { if (watching) onChange(false); }

    void stop() { if (watching) ctx.getContentResolver().unregisterContentObserver(this); watching = false; main.removeCallbacks(look); }

    @Override public void onChange(boolean self) { main.removeCallbacks(look); main.postDelayed(look, 700); }      // several changes per picture

    private long newest() {
        try (Cursor q = ctx.getContentResolver().query(IMAGES, new String[]{MediaStore.Images.Media._ID}, null, null, MediaStore.Images.Media._ID + " DESC")) {
            return q != null && q.moveToFirst() ? q.getLong(0) : 0;
        } catch (RuntimeException e) { return 0; }
    }

    private void check() {
        if (!watching || Pairing.load(ctx) == null) return;
        try (Cursor q = ctx.getContentResolver().query(IMAGES, new String[]{MediaStore.Images.Media._ID},
                MediaStore.Images.Media._ID + " > ? AND " + MediaStore.Images.Media.RELATIVE_PATH + " LIKE '%Screenshots%'", new String[]{String.valueOf(last)}, MediaStore.Images.Media._ID)) {
            while (q != null && q.moveToNext()) {
                if (Link.status != Link.Status.CONNECTED) return;        // catchUp() sends it once the Mac is back
                last = Math.max(last, q.getLong(0));
                Uri u = ContentUris.withAppendedId(IMAGES, q.getLong(0));
                Sender.file(ctx, Sender.enqueue(ctx, u), u);
            }
        } catch (RuntimeException ignored) { }
    }
}
