package dev.amfshr.tradebench.marketdata.jobs;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** When a job's market-day is tried again after failing. */
public final class JobRetry {

    private JobRetry() {
    }

    /** Due unless the trailing failures' backoff has not elapsed: 1×, 2×, 4× … the base, capped. */
    public static boolean due(List<JobRun> runs, JobTuning tuning, Instant now) {
        int failures = 0;
        for (int i = runs.size() - 1; i >= 0 && !runs.get(i).succeeded(); i--) {
            failures++;
        }
        if (failures == 0) {
            return true;
        }
        long factor = 1L << Math.min(failures - 1, 30);
        Duration wait = tuning.retryBase().multipliedBy(factor);
        if (wait.compareTo(tuning.retryCap()) > 0) {
            wait = tuning.retryCap();
        }
        return !now.isBefore(runs.getLast().startedUtc().plus(wait));
    }
}
