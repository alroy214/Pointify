package com.alroy.pointify.enabler;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One in-flight read-only probe. A blocked Binder never creates a queue or a replacement thread. */
final class BoundedStatus {
    private final long timeoutMs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "PointifyBridgeStatus");
        thread.setDaemon(true);
        return thread;
    });
    private Future<Boolean> pending;

    BoundedStatus(long timeoutMs) { this.timeoutMs = timeoutMs; }

    boolean query(Callable<Boolean> probe) {
        final Future<Boolean> current;
        synchronized (this) {
            if (pending == null || pending.isDone()) pending = worker.submit(probe);
            current = pending;
        }
        try {
            return Boolean.TRUE.equals(current.get(timeoutMs, TimeUnit.MILLISECONDS));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException error) {
            // A timeout is an unavailable status, never a successful mutation.
            // Do not cancel/requeue a synchronous Binder call that may still be running.
            return false;
        }
    }
}
