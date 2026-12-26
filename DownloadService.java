package com.instinct.quran2;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Downloads the whole recitation set in the background and encrypts it in one pass at the end.
 *
 * Two phases, in this order on purpose: every file is fetched plain first, and only when the
 * last one is on disk does the encryption pass start and turn NNN.raw into the QRN1 container.
 * A foreground service keeps it alive when the app leaves the screen, and each file resumes
 * from whatever is already written, so a dropped connection costs one file's remainder, not
 * the whole set.
 */
public class DownloadService extends Service {

    static final int NOTIF = 12;
    static final String CHANNEL = "downloads";
    static final String PREFS = "dl";
    static final String STOP = "stop";

    static volatile String status = "";
    static volatile boolean running = false;

    private Thread worker;
    private PowerManager.WakeLock lock;

    public static void start(Context c, int rec) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putInt("reciter", rec).putBoolean(STOP, false).apply();
            Intent i = new Intent(c, DownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void stop(Context c) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(STOP, true).apply();
            c.stopService(new Intent(c, DownloadService.class));
        } catch (Exception ignored) {
        }
    }

    public static boolean isRunning() {
        return running;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "التنزيل", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        startForeground(NOTIF, note("جاري التنزيل", 0, 0));
        if (!running) {
            running = true;
            acquire();
            worker = new Thread(new Runnable() {
                public void run() {
                    work();
                }
            }, "quran-download");
            worker.start();
        }
        return START_STICKY;
    }

    Notification note(String text, int cur, int max) {
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        nb.setContentTitle("القرآن الكريم")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (max > 0) nb.setProgress(max, cur, false);
        return nb.build();
    }

    void post(String text, int cur, int max) {
        status = text;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF, note(text, cur, max));
    }

    void acquire() {
        if (lock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "quran:download");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        }
    }

    void work() {
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final int rec = p.getInt("reciter", 0);

        // phase 1: every file, plain, on disk
        int have = Lib.countDownloaded(this, rec);
        post("جاري التنزيل: " + have + " من " + Surahs.COUNT, have, Surahs.COUNT);
        for (int n = 1; n <= Surahs.COUNT; n++) {
            if (p.getBoolean(STOP, false)) { finish("تم إيقاف التنزيل"); return; }
            if (Lib.downloaded(this, rec, n)) continue;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    Lib.download(this, rec, n);
                } catch (Exception e) {
                }
                if (Lib.downloaded(this, rec, n)) break;
                try {
                    Thread.sleep(1500L * attempt);
                } catch (InterruptedException ignored) {
                }
            }
            int c = Lib.countDownloaded(this, rec);
            post("جاري التنزيل: " + c + " من " + Surahs.COUNT, c, Surahs.COUNT);
        }

        // phase 2: one encryption pass, and it starts only now that the last file has landed
        int enc = 0;
        post("جاري التشفير: 0 من " + Surahs.COUNT, 0, Surahs.COUNT);
        for (int n = 1; n <= Surahs.COUNT; n++) {
            if (p.getBoolean(STOP, false)) { finish("تم إيقاف التشفير"); return; }
            if (Lib.awaitingEncryption(this, rec, n)) Lib.encrypt(this, rec, n);
            if (Lib.stored(this, rec, n)) enc++;
            post("جاري التشفير: " + enc + " من " + Surahs.COUNT, enc, Surahs.COUNT);
        }
        if (enc > 0) RepairJob.schedule(this);
        finish("تم التنزيل والتشفير");
    }

    void finish(String text) {
        status = text;
        running = false;
        if (lock != null && lock.isHeld()) lock.release();
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        if (lock != null && lock.isHeld()) lock.release();
        super.onDestroy();
    }
}
