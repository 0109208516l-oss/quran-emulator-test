package com.instinct.quran2;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * The hadith reminder. It is an alarm with the system, not a Handler inside the app, so the
 * reminder still comes when Android kills the app in the background, and it is re-armed after
 * a reboot.
 */
public class HadithAlarm extends BroadcastReceiver {

    public static final String ACTION = "com.instinct.quran2.HADITH";
    public static final int NOTIFICATION_ID = 77;

    static PendingIntent pending(Context c) {
        Intent i = new Intent(c, HadithAlarm.class).setAction(ACTION);
        int flags = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getBroadcast(c, 0, i, flags);
    }

    /** Schedules the next reminder `every` ms from now. Does nothing when every <= 0. */
    public static void arm(Context c, long every) {
        if (every <= 0) return;
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at = System.currentTimeMillis() + every;
        PendingIntent pi = pending(c);
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Throwable e) {
            // exact alarms refused (no permission on this device): a normal alarm is still far
            // better than a Handler that dies with the process
            try {
                am.set(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (Throwable ignored) {
            }
        }
        c.getSharedPreferences("quran", Context.MODE_PRIVATE).edit()
                .putLong("hadithEvery", every)
                .putLong("hadithNext", at)
                .apply();
        android.util.Log.i("quran", "hadith armed every=" + every + " at=" + at);
    }

    public static void cancel(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pending(c));
        c.getSharedPreferences("quran", Context.MODE_PRIVATE).edit()
                .putLong("hadithEvery", 0L)
                .putLong("hadithNext", 0L)
                .apply();
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        long every = c.getSharedPreferences("quran", Context.MODE_PRIVATE).getLong("hadithEvery", 0L);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            // the alarm list is empty after a reboot: put the reminder back
            if (every > 0) arm(c, every);
            return;
        }
        android.util.Log.i("quran", "hadith alarm fired action=" + action + " every=" + every);
        if (every <= 0) return;
        post(c);
        arm(c, every); // the next one
    }

    static void post(Context c) {
        try {
            Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, "hadith")
                    : new Notification.Builder(c);
            nb.setContentTitle("حديث")
                    .setContentText("صحيح البخاري: إنما الأعمال بالنيات")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setAutoCancel(true);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, nb.build());
                android.util.Log.i("quran", "hadith notification posted");
            }
        } catch (Throwable ignored) {
        }
    }
}
