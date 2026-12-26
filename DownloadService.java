package com.instinct.quran2;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Downloads the whole recitation set in the background and encrypts it in one pass at the end.
 *
 * Two phases, in this order on purpose: every file is fetched plain first, and only when the
 * last one is on disk does the encryption pass start and turn NNN.raw into the QRN1 container.
 *
 * Phones that kill background work aggressively (Funtouch, MIUI and the like) are expected,
 * not an edge case: this service keeps a foreground notification with a live progress bar, it
 * writes down why it stopped, and it puts itself back with an alarm when the task is swiped
 * away. The download job and the boot receiver are the second line, and the activity re-arms
 * the queue every time it opens. A kill therefore costs seconds, never the whole queue.
 */
public class DownloadService extends Service {

    static final int NOTIF = 12;
    static final String CHANNEL = "dl3";   // a fresh channel id: a new one cannot be blocked by an old setting
    static final String PREFS = "dl";
    static final String STOP = "stop";
    static final String ACTIVE = "queueActive";
    static final String EVENT = "lastEvent";

    static final String ACTION_RESUME = "com.instinct.quran2.RESUME_DOWNLOAD";
    static final int ALARM = 21;

    static volatile String status = "";
    static volatile boolean running = false;

    private Thread worker;
    private PowerManager.WakeLock lock;

    // ---------------- outside entry points ----------------

    public static void start(Context c, int rec) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putInt("reciter", rec).putBoolean(STOP, false).putBoolean(ACTIVE, true).apply();
            Intent i = new Intent(c, DownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
            DownloadJob.schedule(c);
        } catch (Exception ignored) {
        }
    }

    public static void stop(Context c) {
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putBoolean(STOP, true).putBoolean(ACTIVE, false)
                    .putString(EVENT, "أوقفته أنت " + now()).apply();
            c.stopService(new Intent(c, DownloadService.class));
        } catch (Exception ignored) {
        }
    }

    public static boolean isRunning() {
        return running;
    }

    /** True while the queue has not been finished or cancelled, even if nothing is running. */
    public static boolean queueActive(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ACTIVE, false);
    }

    public static String lastEvent(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(EVENT, "لا شيء بعد");
    }

    /** Called on app open, after a reboot, and by the download job: picks the queue back up. */
    public static void resumeIfNeeded(Context c) {
        if (!queueActive(c) || isRunning()) return;
        int rec = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("reciter", 0);
        if (Lib.countStored(c, rec) >= Surahs.COUNT && Lib.countDownloaded(c, rec) >= Surahs.COUNT) return;
        try {
            SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            p.edit().putBoolean(STOP, false).putString(EVENT, "استُؤنف التنزيل " + now()).apply();
            Intent i = new Intent(c, DownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    static String now() {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
    }

    static void note(Context c, String what) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(EVENT, what + " " + now()).apply();
    }

    // ---------------- service ----------------

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Build.VERSION.SDK_INT >= 26) {
            // DEFAULT rather than LOW: a silent channel can be collapsed out of sight on some
            // ROMs, and he needs to see this one in the shade while it runs
            // HIGH so the start of a download is a heads-up he cannot miss, then quiet updates:
            // onlyAlertOnce keeps the sound to the first post.
            NotificationChannel ch = new NotificationChannel(CHANNEL, "التنزيل", NotificationManager.IMPORTANCE_HIGH);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF, note("جاري التنزيل", 0, Surahs.COUNT), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF, note("جاري التنزيل", 0, Surahs.COUNT));
            }
        } catch (Exception e) {
            note(this, "تعذّر التشغيل");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            note(this, "بدأ التنزيل");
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

    /** The task was swiped away. Put the service back a few seconds later instead of dying. */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        note(this, "أُغلق التطبيق");
        if (queueActive(this)) {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                Intent i = new Intent(this, DownloadService.class).setAction(ACTION_RESUME);
                int flags = Build.VERSION.SDK_INT >= 23
                        ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                        : PendingIntent.FLAG_UPDATE_CURRENT;
                PendingIntent pi = PendingIntent.getService(this, ALARM, i, flags);
                long at = System.currentTimeMillis() + 5000L;
                try {
                    if (Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                    else am.set(AlarmManager.RTC_WAKEUP, at, pi);
                    note(this, "إعادة التشغيل مجدولة");
                } catch (Exception e) {
                    DownloadJob.schedule(this);
                }
            }
            DownloadJob.schedule(this);
        }
        super.onTaskRemoved(rootIntent);
    }

    Notification note(String text, int cur, int max) {
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        nb.setContentTitle("القرآن الكريم")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setAutoCancel(false)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_HIGH);
        if (Build.VERSION.SDK_INT >= 31) {
            // without this the system may hold a foreground-service notification back for 10s
            nb.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (max > 0) {
            int pct = (int) Math.round(cur * 100.0 / max);
            // the text already says "N من 114"; the percentage is what the collapsed line shows
            nb.setProgress(max, cur, false).setSubText(pct + "%");
        }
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
            if (p.getBoolean(STOP, false)) { finish("تم إيقاف التنزيل", false); return; }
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
            if (p.getBoolean(STOP, false)) { finish("تم إيقاف التشفير", false); return; }
            if (Lib.awaitingEncryption(this, rec, n)) Lib.encrypt(this, rec, n);
            if (Lib.stored(this, rec, n)) enc++;
            post("جاري التشفير: " + enc + " من " + Surahs.COUNT, enc, Surahs.COUNT);
        }
        if (enc > 0) RepairJob.schedule(this);
        finish("تم التنزيل والتشفير", true);
    }

    void finish(String text, boolean done) {
        status = text;
        running = false;
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        p.edit().putBoolean(ACTIVE, done ? false : queueActive(this))
                .putString(EVENT, (done ? "تم التنزيل والتشفير " : "توقف ") + now()).apply();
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
        note(this, "أوقفه النظام");
        if (lock != null && lock.isHeld()) lock.release();
        super.onDestroy();
    }
}
