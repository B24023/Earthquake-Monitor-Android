package jp.earthquakemonitor.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

public final class UpdateCheckService extends JobService {
    private static final int JOB_ID = 501;
    private JobParameters activeJob;

    static void syncSchedule(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (PushClient.available(context) || !AppUpdates.backgroundNoticesEnabled(context)) {
            jobs.cancel(JOB_ID);
        } else if (jobs.getPendingJob(JOB_ID) == null) {
            JobInfo check = new JobInfo.Builder(JOB_ID, new ComponentName(context, UpdateCheckService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(AppUpdates.CHECK_INTERVAL_MS)
                    .setPersisted(true)
                    .build();
            if (jobs.schedule(check) != JobScheduler.RESULT_SUCCESS) {
                Log.w("QuakeUpdate", "Android could not schedule the update check");
            }
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        if (PushClient.available(this) || !AppUpdates.backgroundNoticesEnabled(this)) return false;
        activeJob = params;
        AppUpdates.check(this, update -> {
            if (activeJob != params) return;
            activeJob = null;
            AppUpdates.notifyInBackground(this, update);
            jobFinished(params, false);
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        if (activeJob == params) activeJob = null;
        return false;
    }
}
