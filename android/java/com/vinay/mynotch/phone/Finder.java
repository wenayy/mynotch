package com.vinay.mynotch.phone;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

/** "Ring my phone": alarm sound at full volume for 45 seconds, silent mode or not, then everything back as it was. Main thread. */
final class Finder {
    private final Context ctx;
    private final Runnable ended;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable giveUp = () -> { if (stop()) end(); };
    private MediaPlayer player;
    private int volume = -1, filter = -1;

    Finder(Context c, Runnable ended) { ctx = c; this.ended = ended; }

    private void end() { ended.run(); }

    void start() throws Exception {
        if (player != null) return;
        AudioManager audio = ctx.getSystemService(AudioManager.class);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        try {
            // Do Not Disturb normally lets alarms through; "total silence" doesn't, so switch to alarms-only meanwhile.
            if (nm.isNotificationPolicyAccessGranted() && nm.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_NONE) {
                filter = NotificationManager.INTERRUPTION_FILTER_NONE;
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS);
            }
            volume = audio.getStreamVolume(AudioManager.STREAM_ALARM);
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        } catch (SecurityException ignored) { }
        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            android.net.Uri tone = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_ALARM);
            p.setDataSource(ctx, tone != null ? tone : Settings.System.DEFAULT_ALARM_ALERT_URI);
            p.setLooping(true);
            p.prepare();
            p.start();
        } catch (Exception e) { p.release(); restore(); throw e; }
        player = p;
        main.postDelayed(giveUp, 45_000);
        if (Settings.canDrawOverlays(ctx)) ctx.startActivity(new Intent(ctx, RingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** True if it was ringing. */
    boolean stop() {
        main.removeCallbacks(giveUp);
        if (player == null) return false;
        player.release();
        player = null;
        restore();
        RingActivity.close();
        return true;
    }

    /** Stopped by hand on the phone. */
    void found() { if (stop()) end(); }

    private void restore() {
        try {
            if (volume >= 0) ctx.getSystemService(AudioManager.class).setStreamVolume(AudioManager.STREAM_ALARM, volume, 0);
            if (filter >= 0) ctx.getSystemService(NotificationManager.class).setInterruptionFilter(filter);
        } catch (SecurityException ignored) { }
        volume = filter = -1;
    }
}
