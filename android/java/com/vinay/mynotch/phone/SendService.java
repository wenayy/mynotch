package com.vinay.mynotch.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;

/** Keeps sending while you do something else. Holds the right to read what was shared until it's through. */
public final class SendService extends Service {
    private static final int ID = 7;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Transfers.Item> batch = new ArrayList<>();

    static void send(Context c, List<Uri> files) {
        if (files.isEmpty()) return;
        ClipData clip = ClipData.newRawUri("", files.get(0));
        for (int i = 1; i < files.size(); i++) clip.addItem(new ClipData.Item(files.get(i)));
        Intent i = new Intent(c, SendService.class).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(clip);
        c.startForegroundService(i);
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("sending", "Sending to your Mac", NotificationManager.IMPORTANCE_LOW));
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); else startForeground(ID, note());
        if (i != null && "cancel".equals(i.getAction())) for (Transfers.Item t : batch) if (t.active()) Sender.cancel(t);
        ClipData clip = i == null ? null : i.getClipData();
        for (int n = 0; clip != null && n < clip.getItemCount(); n++) {
            Uri u = clip.getItemAt(n).getUri();
            if (u == null) continue;
            Transfers.Item t = Sender.enqueue(this, u);
            batch.add(t);
            Sender.worker.execute(() -> Sender.file(this, t, u));
        }
        Sender.worker.execute(() -> main.post(() -> stopSelf(startId)));     // after this lot; a newer start keeps us alive
        main.removeCallbacks(tick);
        main.post(tick);
        return START_NOT_STICKY;
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() { getSystemService(NotificationManager.class).notify(ID, note()); main.postDelayed(this, 700); }
    };

    @Override public void onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy(); }

    /** Android 15 allows six hours of this a day. Nothing over a hotspot should come close. */
    @Override public void onTimeout(int startId, int type) { for (Transfers.Item t : batch) if (t.active()) Sender.cancel(t); stopSelf(); }

    private Notification note() {
        int done = 0;
        Transfers.Item now = null;
        for (Transfers.Item t : batch) { if (!t.active()) done++; else if (now == null) now = t; }
        PendingIntent open = PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class).setAction(MainActivity.SENT), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, SendService.class).setAction("cancel"), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, "sending").setSmallIcon(R.drawable.i_up).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
                .setContentTitle(now == null ? "Sending to your Mac" : now.name)
                .setContentText(batch.size() > 1 ? (Math.min(done + 1, batch.size())) + " of " + batch.size() : "To your Mac")
                .setProgress(100, now == null ? 0 : now.percent(), now == null || now.size <= 0)
                .addAction(new Notification.Action.Builder(null, "Cancel", stop).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED);     // quick files need no notification
        return b.build();
    }
}
