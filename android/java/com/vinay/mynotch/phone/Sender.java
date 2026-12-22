package com.vinay.mynotch.phone;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/** Phone → Mac: files to its Shelf, text to its clipboard. One file at a time, whichever screen asked. */
final class Sender {
    static final long MAX = 2_000_000_000L;
    static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile HttpURLConnection current;
    private static volatile Transfers.Item moving;
    private static volatile long movedAt;
    private static volatile boolean stalled;

    private Sender() { }

    /** The message is written for the person, not for a log. */
    static final class Problem extends IOException { Problem(String s) { super(s); } }

    static Transfers.Item enqueue(Context c, Uri u) {
        ContentResolver r = c.getContentResolver();
        String name = null, mime = r.getType(u);
        long size = -1;
        try (Cursor q = r.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (q != null && q.moveToFirst()) { name = q.getString(0); if (!q.isNull(1)) size = q.getLong(1); }
        } catch (RuntimeException ignored) { }
        if (name == null || name.isEmpty()) {
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            name = "From phone" + (ext == null ? "" : "." + ext);
        }
        return Transfers.add(c, new Transfers.Item(Wire.requestId(), name, mime == null ? "" : mime, true, Math.max(0, size), System.currentTimeMillis()));
    }

    /** Runs on the worker. The outcome ends up in the item. */
    static void file(Context c, Transfers.Item t, Uri u) {
        if (t.cancelled) { Transfers.set(c, t, Transfers.CANCELLED, null); return; }
        // The screen may go off during a long video; the upload shouldn't.
        PowerManager.WakeLock lock = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mynotch:send");
        lock.acquire(60 * 60_000L);
        moving = t;
        Transfers.set(c, t, Transfers.MOVING, null);
        try {
            Transfers.makeThumb(c, t, u);
            send(c, t, u);
            t.done = t.size;
            Transfers.set(c, t, Transfers.DONE, null);
        } catch (Exception e) {
            if (t.cancelled) Transfers.set(c, t, Transfers.CANCELLED, null);
            else Transfers.set(c, t, Transfers.FAILED, explain(e));
        } finally { moving = null; lock.release(); }
    }

    static void cancel(Transfers.Item t) {
        t.cancelled = true;
        HttpURLConnection c = current;
        if (t == moving && c != null) new Thread(c::disconnect).start();
    }

    static String explain(Exception e) {
        if (e instanceof Problem) return e.getMessage();
        if (e instanceof Wire.Rejected) return "Your Mac doesn't know this phone. Scan its code again.";
        if (e instanceof FileNotFoundException || e instanceof SecurityException) return "This phone wouldn't open the file. Share it again.";
        if (stalled) return "Your Mac stopped responding. Check that it's awake, then send it again.";
        if (e instanceof ConnectException || e instanceof SocketTimeoutException || e instanceof NoRouteToHostException)
            return "Can't reach your Mac. Check that it's awake and on this phone's hotspot or the same Wi-Fi.";
        return "The connection dropped. Send it again.";
    }

    private interface Source { InputStream open() throws IOException; }

    private static void send(Context c, Transfers.Item t, Uri u) throws IOException {
        // Another app could hand us a file:// path into our own storage; only accept shared content.
        if (!ContentResolver.SCHEME_CONTENT.equals(u.getScheme())) throw new Problem("That app didn't share a readable file.");
        ContentResolver r = c.getContentResolver();
        long size = -1;
        try (AssetFileDescriptor f = r.openAssetFileDescriptor(u, "r")) { if (f != null) size = f.getLength(); }
        if (size == 0) throw new Problem("This file is empty.");
        if (size > 0) { t.size = size; retry(c, t, () -> r.openInputStream(u), size); return; }
        // Size unknown (some cloud files): the Mac needs it up front, so spool to disk first.
        File tmp = File.createTempFile("share", null, c.getCacheDir());
        try {
            try (InputStream in = r.openInputStream(u)) { spool(in, tmp); }
            if (tmp.length() == 0) throw new Problem("This file is empty.");
            t.size = tmp.length();
            retry(c, t, () -> new FileInputStream(tmp), tmp.length());
        } finally { tmp.delete(); }
    }

    static void text(Context c, String s) throws IOException {
        byte[] d = s.getBytes(StandardCharsets.UTF_8);
        if (s.trim().isEmpty()) throw new Problem("There's no text to send.");
        if (d.length > 1_000_000) throw new Problem("That text is too long. 1 MB at most.");
        retry(c, null, () -> new ByteArrayInputStream(d), d.length);
    }

    private static void retry(Context c, Transfers.Item t, Source src, long size) throws IOException {
        if (size > MAX) throw new Problem("Files can be 2 GB at most.");
        for (int n = 1; ; n++) {
            try { attempt(c, t, src, size); return; }
            catch (Problem e) { throw e; }
            catch (IOException e) {
                if (stalled || n == 3 || (t != null && t.cancelled) || e instanceof FileNotFoundException) throw e;
                boolean moved = Link.lookUp(c);
                // Nothing is listening and it hasn't moved: more tries only make the person wait.
                if (!moved && n == 2 && (e instanceof ConnectException || e instanceof SocketTimeoutException)) throw e;
                if (!moved) SystemClock.sleep(1000);
            }
        }
    }

    private static void attempt(Context ctx, Transfers.Item t, Source src, long size) throws IOException {
        if (Pairing.load(ctx) == null) throw new Problem("Connect this phone to your Mac first.");
        stalled = false;
        movedAt = SystemClock.elapsedRealtime();
        HttpURLConnection c = null;
        Runnable watch = null;
        try {
            // Asked first: a "no" halfway through an upload tends to get lost.
            try (Pipe p = Pipe.ask(ctx, new JSONObject().put("op", "may").put("for", size), 10_000)) {
                if (!p.head.optBoolean("ok")) throw new Problem("Your Mac's disk is full.");
            }
            JSONObject head = new JSONObject().put("op", t == null ? "text" : "file");
            if (t != null) head.put("name", t.name);
            try (Pipe p = new Pipe(ctx, head, size, 60_000); InputStream in = src.open()) {
                current = c = p.t.c;
                watch = watch(c);
                p.t.begin();
                copy(in, p.t, t, size);
                if (!p.answer().optBoolean("ok")) throw new IOException("refused");
            }
        } catch (GeneralSecurityException | JSONException e) { throw new IOException(e); }
        finally { if (watch != null) main.removeCallbacks(watch); current = null; }
    }

    /** Android never times out a stuck upload by itself, for instance when the Mac's lid closes halfway. */
    private static Runnable watch(HttpURLConnection c) {
        Runnable w = new Runnable() {
            @Override public void run() {
                if (current != c) return;
                if (SystemClock.elapsedRealtime() - movedAt > 30_000) { stalled = true; new Thread(c::disconnect).start(); }
                else main.postDelayed(this, 5000);
            }
        };
        main.postDelayed(w, 5000);
        return w;
    }

    private static void copy(InputStream in, Wire.Transfer to, Transfers.Item t, long size) throws IOException, GeneralSecurityException {
        if (in == null) throw new FileNotFoundException();
        byte[] buf = new byte[Wire.PIECE];
        for (long left = size; left > 0; ) {
            int n = 0, want = (int) Math.min(left, buf.length);
            for (int r; n < want; n += r) if ((r = in.read(buf, n, want - n)) < 0) throw new Problem("The file changed while it was being sent. Send it again.");
            if (t != null && t.cancelled) throw new IOException("cancelled");
            to.write(buf, want);
            left -= want;
            movedAt = SystemClock.elapsedRealtime();
            if (t != null) t.done = size - left;
        }
    }

    private static void spool(InputStream in, File to) throws IOException {
        if (in == null) throw new FileNotFoundException();
        try (OutputStream o = new FileOutputStream(to)) {
            byte[] buf = new byte[256 * 1024];
            long all = 0;
            for (int n; (n = in.read(buf)) > 0; o.write(buf, 0, n)) if ((all += n) > MAX) throw new Problem("Files can be 2 GB at most.");
        }
    }

    /** The text on the Mac's clipboard ("clipboard"), or what's on its Shelf ("shelf"). */
    static String get(Context c, String op) throws IOException {
        if (Pairing.load(c) == null) throw new Problem("Connect this phone to your Mac first.");
        try { return fetch(c, op); }
        catch (Problem | Wire.Rejected e) { throw e; }
        catch (IOException e) { if (!Link.lookUp(c)) throw e; return fetch(c, op); }
    }

    private static String fetch(Context c, String op) throws IOException {
        try (Pipe p = Pipe.ask(c, new JSONObject().put("op", op), 10_000)) {
            if (!p.head.optBoolean("ok")) throw new Problem("That was copied from a password manager, so it stays on the Mac.");
            if (p.size() > 8_000_000) throw new Problem("That text is too long.");
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            p.each(d -> o.write(d, 0, d.length));
            return new String(o.toByteArray(), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | JSONException e) { throw new IOException(e); }
    }
}
