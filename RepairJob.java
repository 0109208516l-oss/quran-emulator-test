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
 * The 12-hour repair. It verifies every stored container for real (header, minimum size, and
 * the length and SHA-256 recorded at download), repairs what fails by fetching it again, and
 * stays armed until the whole library is present and verified. Only then does it disarm.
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
                int checked = 0, sound = 0, broken = 0, fixed = 0, missing = 0;
                StringBuilder log = new StringBuilder();
                for (int rec = 0; rec < Lib.REC_ID.length; rec++) {
                    if (Lib.countStored(RepairJob.this, rec) == 0) continue; // reciter never used
                    for (int n = 1; n <= Surahs.COUNT; n++) {
                        File f = Lib.enc(RepairJob.this, rec, n);
                        if (!f.exists()) {
                            missing++;
                            continue;
                        }
                        checked++;
                        if (Lib.ok(RepairJob.this, rec, n)) {
                            sound++;
                            continue;
                        }
                        broken++;
                        boolean done;
                        try {
                            Lib.fetch(RepairJob.this, rec, n);
                            done = Lib.ok(RepairJob.this, rec, n);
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
                        + " · تالفة: " + broken + " · أُصلح: " + fixed
                        + (missing > 0 ? " · ناقصة: " + missing : "");
                if (log.length() > 0) report = report + "\n" + log.toString();
                SharedPreferences p = getSharedPreferences("repair", MODE_PRIVATE);
                p.edit().putString("lastReport", report)
                        .putLong("lastRun", System.currentTimeMillis())
                        .putInt("checked", checked).putInt("sound", sound)
                        .putInt("broken", broken).putInt("fixed", fixed)
                        .putInt("missing", missing).apply();
                // Disarm only when every reciter in use holds all 114 containers and every one
                // verified. A library that is still filling up, or damage that could not be
                // repaired, keeps the 12-hour watch armed so the next pass can fix it.
                boolean complete = missing == 0 && (broken - fixed) == 0;
                if (complete) {
                    cancel(RepairJob.this);
                    p.edit().putBoolean("armed", false).apply();
                } else {
                    schedule(RepairJob.this);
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
