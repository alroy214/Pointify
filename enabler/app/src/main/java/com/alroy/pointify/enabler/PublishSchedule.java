package com.alroy.pointify.enabler;

/** A single retry stream: no parallel requests, bounded backoff and low-frequency health renewal. */
final class PublishSchedule {
    static final long INITIAL_MS = 10_000;
    static final long HEALTH_MS = 60_000;
    private static final long[] RETRY_MS = {2_000, 5_000, 10_000, 30_000, 60_000};
    private int failures;
    long nextDelay(boolean success) {
        if (success) {
            failures = 0;
            return HEALTH_MS;
        }
        long delay = RETRY_MS[Math.min(failures, RETRY_MS.length - 1)];
        if (failures < RETRY_MS.length - 1) failures++;
        return delay;
    }
}
