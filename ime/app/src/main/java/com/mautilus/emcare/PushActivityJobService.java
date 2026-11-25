package com.mautilus.emcare;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Optional JobScheduler integration; must be declared and scheduled separately. */
public class PushActivityJobService extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        new PushData().push(getApplicationContext(), () -> jobFinished(params, false));
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        // Pending / in-flight records are retained for next retry.
        return true;
    }
}
