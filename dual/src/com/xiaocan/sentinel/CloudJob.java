package com.xiaocan.sentinel.dual;

import android.app.job.JobParameters;
import android.app.job.JobService;

public final class CloudJob extends JobService {
    private final java.util.Set<JobParameters> running=java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    @Override public boolean onStartJob(JobParameters params) {
        running.add(params);
        CloudSync.submit(this, () -> {
            if (running.remove(params)) {
                jobFinished(params, false);
            }
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        running.remove(params);
        if (running.isEmpty()) CloudSync.invalidate();
        return false;
    }
}
