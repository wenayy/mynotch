package com.vinay.mynotch.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Files sent from the Mac: fetched one by one into Downloads/MyNotch. */
final class Inbox {
    private final Context ctx;
    private final Consumer<JSONObject> out;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, JSONObject> known = new HashMap<>();      // id → what we told the Mac; it asks again after a reconnect
    private static final JSONObject BUSY = new JSONObject();

    Inbox(Context c, Consumer<JSONObject> out) { ctx = c; this.out = out; }

    /** Asked for by hand, from the Mac's Shelf: fine to fetch twice, just not at the same time. */
    void again(String id, String name, long size) {
        for (Transfers.Item t : Transfers.all(ctx)) if (t.id.equals(id) && t.active()) return;
        synchronized (known) { known.remove(id); }
        fetch(id, name, size);
    }

    void fetch(String id, String name, long size) {
        synchronized (known) {
            JSONObject said = known.putIfAbsent(id, BUSY);
            if (said != null) { if (said != BUSY) out.accept(said); return; }        // it never heard that we have it
        }
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase());
        Transfers.Item item = Transfers.add(ctx, new Transfers.Item(id, name, type == null ? "application/octet-stream" : type, false, size, System.currentTimeMillis()));
        worker.execute(() -> {
            PowerManager.WakeLock lock = ctx.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mynotch:file");
            lock.acquire(60 * 60_000L);
            String problem = null;
            Transfers.set(ctx, item, Transfers.MOVING, null);
            try {
                for (int attempt = 1; ; attempt++) {
                    try { save(id, name.replaceAll("[/\\\\:*?\"<>|\\x00-\\x1f]", "_"), size, item); break; }
                    catch (Final e) { throw e; }
                    catch (Wire.Rejected e) { throw new Final("Your Mac doesn't know this phone. Scan its code again."); }
                    catch (IOException e) {
                        if (attempt == 4) throw e;
                        Thread.sleep(2000L * attempt);
                        Link.lookUp(ctx);
                    }
                }
            } catch (Final e) { problem = e.getMessage(); }
            catch (Exception e) { problem = "The connection kept dropping"; }
            finally { lock.release(); }
            Transfers.set(ctx, item, problem == null ? Transfers.DONE : Transfers.FAILED, problem);
            try {
                JSONObject said = new JSONObject().put("e", "got").put("id", id).put("ok", problem == null).put("why", problem);
                synchronized (known) { if (problem == null) known.put(id, said); else known.remove(id); }      // sending it again may work
                out.accept(said);
            } catch (JSONException ignored) { }
        });
    }

    /** Trying again won't help. */
    private static final class Final extends IOException { Final(String s) { super(s); } }

    private void save(String id, String name, long size, Transfers.Item item) throws IOException {
        if (Environment.getDataDirectory().getUsableSpace() < size + 200_000_000L) throw new Final("Your phone is almost full");
        if (Pairing.load(ctx) == null) throw new Final("Not paired");
        String mime = item.mime;
        ContentResolver r = ctx.getContentResolver();
        Uri saved = null;
        File plain = null;
        boolean ok = false;
        try (Pipe p = Pipe.ask(ctx, new JSONObject().put("op", "get").put("id", id), 30_000)) {
            if (!p.head.optBoolean("ok")) throw new Final("That file is no longer on your Mac");
            OutputStream to;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, mime);
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MyNotch");
                v.put(MediaStore.Downloads.IS_PENDING, 1);
                saved = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (saved == null) throw new Final("Android wouldn't save it");
                to = r.openOutputStream(saved);
            } else {
                plain = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name);
                to = new FileOutputStream(plain);
            }
            item.done = 0;
            item.size = p.size();
            try (OutputStream o = to) { p.each(d -> { o.write(d); item.done += d.length; }); }
            if (saved != null) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                r.update(saved, v, null, null);
            }
            ok = true;
        } catch (GeneralSecurityException | JSONException e) { throw new IOException(e); }
        finally {
            if (!ok && saved != null) r.delete(saved, null, null);
            if (!ok && plain != null) plain.delete();
        }
        if (saved == null) return;
        item.uri = saved.toString();
        Transfers.makeThumb(ctx, item, saved);
        if (Prefs.on(ctx, "tell", true)) announce(name, saved, mime);
    }

    private void announce(String name, Uri file, String mime) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (!nm.areNotificationsEnabled()) return;
        nm.createNotificationChannel(new NotificationChannel("files", "Files from your Mac", NotificationManager.IMPORTANCE_LOW));
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(file, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        nm.notify(file.toString(), 1, new Notification.Builder(ctx, "files").setSmallIcon(R.drawable.i_down)
                .setContentTitle(name).setContentText("From your Mac, in Downloads").setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, file.hashCode(), view, PendingIntent.FLAG_IMMUTABLE)).build());
    }
}
