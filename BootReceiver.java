package com.instinct.quran2;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a reboot: pick the download queue back up and keep the backstop job armed. */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent intent) {
        try {
            if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
            DownloadJob.schedule(c);
            DownloadService.resumeIfNeeded(c);
        } catch (Exception ignored) {
        }
    }
}
