package com.instinct.quran2;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * The backstop for phones that kill a foreground service anyway. Every fifteen minutes the
 * system asks whether the download queue still has work, and if it does the service is put
 * back. A kill then costs at most a quarter of an hour, and the files already on disk are
 * kept because the queue resumes instead of starting over.
 */
public class DownloadJob extends JobService {

    static final int ID = 4208;

    public static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            // rescheduling a pending periodic job every time would cancel the running one
            if (js.getPendingJob(ID) != null) return;
            JobInfo j = new JobInfo.Builder(ID, new ComponentName(c, DownloadJob.class))
                    .setPeriodic(15 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build();
            js.schedule(j);
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        try {
            if (DownloadService.queueActive(this)) DownloadService.resumeIfNeeded(this);
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return DownloadService.queueActive(this);
    }
}
