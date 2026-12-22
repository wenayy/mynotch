package com.vinay.mynotch.phone;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Share → MyNotch: streams files to the Mac's Shelf, or text to its clipboard. */
public final class ShareActivity extends Activity {
    private TextView label;
    private ProgressBar bar;
    private Button button;
    private volatile boolean cancelled, finished, stalled;
    private volatile long movedAt;
    private volatile HttpURLConnection current;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int p = Math.round(24 * getResources().getDisplayMetrics().density);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(p, p, p, p / 2);
        label = new TextView(this);
        label.setTextSize(17);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText("Cancel");
        button.setAllCaps(false);
        button.setOnClickListener(x -> finish());
        v.addView(label, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = p / 2;
        v.addView(bar, bp);
        v.addView(button, new LinearLayout.LayoutParams(-2, -2));
        setContentView(v);
        getWindow().setLayout(-1, -2);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        Pairing pair = Pairing.load(this);
        if (pair == null) { fail("Connect this phone first: open the Phone tab in MyNotch on your Mac and scan the code."); return; }
        label.setText("Sending to your Mac");
        new Thread(() -> {
            // The screen may go off during a long video; the upload shouldn't.
            PowerManager.WakeLock lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mynotch:share");
            lock.acquire(60 * 60_000L);
            try { sendAll(pair); } finally { lock.release(); }
        }, "mynotch-share").start();
        label.postDelayed(this::watch, 5000);
    }

    /** Android never times out a stuck upload by itself, for instance when the Mac's lid closes halfway. */
    private void watch() {
        if (cancelled || finished) return;
        HttpURLConnection c = current;
        if (c != null && SystemClock.elapsedRealtime() - movedAt > 30_000) { stalled = true; new Thread(c::disconnect).start(); }
        label.postDelayed(this::watch, 5000);
    }

    @Override protected void onDestroy() {
        cancelled = true;
        HttpURLConnection c = current;
        if (c != null) new Thread(c::disconnect).start();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void sendAll(Pairing pair) {
        try {
            Intent i = getIntent();
            List<Uri> files = new ArrayList<>();
            if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
                List<Uri> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (l != null) files.addAll(l);
            } else if (i.getParcelableExtra(Intent.EXTRA_STREAM) != null) files = Collections.singletonList(i.getParcelableExtra(Intent.EXTRA_STREAM));

            CharSequence text = i.getCharSequenceExtra(Intent.ACTION_PROCESS_TEXT.equals(i.getAction()) ? Intent.EXTRA_PROCESS_TEXT : Intent.EXTRA_TEXT);
            if (files.isEmpty()) {
                if (text == null || text.length() == 0) { fail("There was nothing to send."); return; }
                byte[] d = text.toString().getBytes(StandardCharsets.UTF_8);
                upload(pair, "text", () -> new ByteArrayInputStream(d), d.length, "Copying to your Mac");
                done("Copied to your Mac's clipboard");
                return;
            }
            for (int n = 0; n < files.size(); n++) sendFile(pair, files.get(n), files.size() == 1 ? "" : " (" + (n + 1) + " of " + files.size() + ")");
            done(files.size() == 1 ? "On your Mac's Shelf" : files.size() + " files on your Mac's Shelf");
        } catch (ConnectException | SocketTimeoutException e) {
            fail("Can't reach your Mac. Check that it's awake and on this phone's hotspot or the same Wi-Fi.");
        } catch (Exception e) {
            if (stalled) fail("Your Mac stopped responding. Check that it's awake, then share again.");
            else fail("Sending stopped: " + (e.getMessage() == null ? "unknown problem" : e.getMessage()));
        }
    }

    private interface Source { InputStream open() throws IOException; }

    private void sendFile(Pairing pair, Uri u, String count) throws IOException {
        // Another app could hand us a file:// path into our own storage; only accept shared content.
        if (!ContentResolver.SCHEME_CONTENT.equals(u.getScheme())) throw new IOException("that app didn't share a readable file");
        ContentResolver r = getContentResolver();
        String name = null;
        long size = -1;
        try (Cursor c = r.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (RuntimeException ignored) { }
        try (AssetFileDescriptor f = r.openAssetFileDescriptor(u, "r")) { if (f != null) size = f.getLength(); }
        if (name == null || name.isEmpty()) {
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(r.getType(u));
            name = "From phone" + (ext == null ? "" : "." + ext);
        }
        String path = "file?name=" + URLEncoder.encode(name, "UTF-8"), title = "Sending " + name + count;
        if (size == 0) throw new IOException(name + " is empty");
        if (size > 0) { upload(pair, path, () -> r.openInputStream(u), size, title); return; }
        // Size unknown (some cloud files): the Mac needs it up front, so spool to disk first.
        File tmp = File.createTempFile("share", null, getCacheDir());
        try {
            try (InputStream in = r.openInputStream(u); OutputStream o = new FileOutputStream(tmp)) { copy(in, o, -1, title); }
            if (tmp.length() == 0) throw new IOException(name + " is empty");
            upload(pair, path, () -> new FileInputStream(tmp), tmp.length(), title);
        } finally { tmp.delete(); }
    }

    private void upload(Pairing pair, String path, Source src, long size, String title) throws IOException {
        if (size > 2_000_000_000L) throw new IOException("files can be 2 GB at most");
        SharedPreferences s = Pairing.prefs(this);
        if (s.getString("ip", null) == null) Link.lookUp(this);
        try { attempt(s, pair, path, src, size, title); }
        catch (ConnectException | SocketTimeoutException e) {
            if (!Link.lookUp(this)) throw e;
            attempt(s, pair, path, src, size, title);
        }
    }

    private void attempt(SharedPreferences s, Pairing pair, String path, Source src, long size, String title) throws IOException {
        String ip = s.getString("ip", null);
        if (ip == null) throw new ConnectException();
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + ip + ":" + s.getInt("port", 51515) + "/d/" + pair.token + "/" + path).openConnection();
        current = c;
        movedAt = SystemClock.elapsedRealtime();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(60000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(size);
            try (InputStream in = src.open(); OutputStream o = c.getOutputStream()) { copy(in, o, size, title); }
            catch (IOException e) {
                // The Mac hangs up early when it refuses a file; its reason may still be readable.
                int code = -1;
                if (!stalled && !cancelled) try { code = c.getResponseCode(); } catch (IOException ignored) { }
                if (code == 507) throw new IOException("your Mac's disk is full");
                throw e;
            }
            int code = c.getResponseCode();
            if (code == 404) throw new IOException("the Mac forgot this phone, scan its code again");
            if (code == 507) throw new IOException("the Mac's disk is full");
            if (code != 200) throw new IOException("the Mac answered " + code);
        } finally { current = null; c.disconnect(); }
    }

    private void copy(InputStream in, OutputStream o, long size, String title) throws IOException {
        byte[] buf = new byte[256 * 1024];
        long sent = 0, shownAt = 0;
        for (int n; (n = in.read(buf)) > 0; ) {
            if (cancelled) throw new IOException("cancelled");
            o.write(buf, 0, n);
            sent += n;
            movedAt = SystemClock.elapsedRealtime();
            if (size < 0 && sent > 2_000_000_000L) throw new IOException("files can be 2 GB at most");
            long now = System.currentTimeMillis();
            if (now - shownAt < 100) continue;
            shownAt = now;
            int part = size > 0 ? (int) (sent * 1000 / size) : 0;
            runOnUiThread(() -> { label.setText(title); bar.setIndeterminate(size <= 0); bar.setProgress(part); });
        }
    }

    private void done(String s) {
        finished = true;
        runOnUiThread(() -> {
            label.setText(s);
            bar.setIndeterminate(false);
            bar.setProgress(1000);
            button.setText("Done");
            label.postDelayed(this::finish, 1400);
        });
    }

    private void fail(String s) {
        finished = true;
        runOnUiThread(() -> { label.setText(s); bar.setVisibility(android.view.View.GONE); button.setText("Close"); });
    }
}
