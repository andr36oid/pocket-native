package io.github.pocketnative;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/** Reconciles the queue and imported library when Android restores their prerequisites. */
public final class ConsoleEvents extends BroadcastReceiver {
    private static final int CHARGING_JOB = 4095;

    static void whenCharging(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(CHARGING_JOB) == null) {
            scheduler.schedule(new JobInfo.Builder(CHARGING_JOB, new ComponentName(context, Charging.class))
                    .setRequiresCharging(true).setPersisted(true).build());
        }
    }

    public static final class Charging extends JobService {
        @Override public boolean onStartJob(JobParameters params) {
            ConsoleBuilder.kick(this);
            return false;
        }

        @Override public boolean onStopJob(JobParameters params) {
            return false;
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_MEDIA_UNMOUNTED.equals(action) || Intent.ACTION_MEDIA_EJECT.equals(action)) {
            context.getContentResolver().notifyChange(GamesProvider.GAMES, null);
            return;
        }
        if (!Intent.ACTION_POWER_CONNECTED.equals(action)) CardImportService.request(context);
        ConsoleBuilder.kick(context);
    }
}
