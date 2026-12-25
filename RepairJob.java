package com.instinct.quran2;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * The 12-hour repair. It verifies every stored container for real (header, declared length,
 * minimum size), repairs what fails by fetching it again, and disarms itself after a pass
 * that found nothing to do. The library changing arms it again.
 */
public class RepairJob extends JobService {

    public static final int JOB_ID = 4207;

    public static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, RepairJob.class))
                    .setPeriodic(12L * 60L * 60L * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(false);
            int r = js.schedule(b.build());
            android.util.Log.i("quran", "repair schedule result=" + r + " job=" + JOB_ID);
            c.getSharedPreferences("repair", Context.MODE_PRIVATE).edit()
                    .putBoolean("armed", r == JobScheduler.RESULT_SUCCESS)
                    .putString("scheduleResult", String.valueOf(r))
                    .putString("scheduleError", "none")
                    .apply();
        } catch (Throwable e) {
            android.util.Log.e("quran", "repair schedule failed: " + e);
            c.getSharedPreferences("repair", Context.MODE_PRIVATE).edit()
                    .putString("scheduleResult", "threw")
                    .putString("scheduleError", String.valueOf(e))
                    .apply();
        }
    }

    public static void cancel(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) js.cancel(JOB_ID);
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                int checked = 0, sound = 0, broken = 0, fixed = 0;
                StringBuilder log = new StringBuilder();
                for (int rec = 0; rec < Lib.REC_ID.length; rec++) {
                    for (int n = 1; n <= Surahs.COUNT; n++) {
                        File f = Lib.enc(RepairJob.this, rec, n);
                        if (!f.exists()) continue;
                        checked++;
                        if (Lib.ok(f)) {
                            sound++;
                            continue;
                        }
                        broken++;
                        boolean done;
                        try {
                            Lib.fetch(RepairJob.this, rec, n);
                            done = Lib.ok(Lib.enc(RepairJob.this, rec, n));
                        } catch (Exception e) {
                            done = false;
                        }
                        String tag = Lib.REC_ID[rec] + "/" + Surahs.three(n);
                        if (done) {
                            fixed++;
                            log.append("أُصلح ").append(tag).append(" · ");
                        } else {
                            f.delete();
                            log.append("حُذف ").append(tag).append(" · ");
                        }
                    }
                }
                String report = "إصلاح تلقائي: فُحصت " + checked + " · سليمة: " + sound
                        + " · تالفة: " + broken + " · أُصلح: " + fixed;
                if (log.length() > 0) report = report + "\n" + log.toString();
                SharedPreferences p = getSharedPreferences("repair", MODE_PRIVATE);
                p.edit().putString("lastReport", report)
                        .putLong("lastRun", System.currentTimeMillis())
                        .putInt("checked", checked).putInt("sound", sound)
                        .putInt("broken", broken).putInt("fixed", fixed).apply();
                if (broken == 0) {
                    cancel(RepairJob.this);
                    p.edit().putBoolean("armed", false).apply();
                }
                jobFinished(params, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
