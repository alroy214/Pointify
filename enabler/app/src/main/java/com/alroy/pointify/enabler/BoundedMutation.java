package com.alroy.pointify.enabler;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** At most one unresolved mutation, no cancellation fiction, no queued retry. */
final class BoundedMutation {
    enum Outcome { ACCEPTED, REJECTED, UNKNOWN, BUSY }
    private final long timeoutMs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "PointifyBridgeMutation");
        thread.setDaemon(true);
        return thread;
    });
    private Future<Outcome> pending;

    BoundedMutation(long timeoutMs) { this.timeoutMs = timeoutMs; }

    Outcome submit(Callable<Outcome> operation) {
        final Future<Outcome> current;
        synchronized (this) {
            if (pending != null && !pending.isDone()) return Outcome.BUSY;
            pending = worker.submit(operation);
            current = pending;
        }
        try {
            Outcome result = current.get(timeoutMs, TimeUnit.MILLISECONDS);
            return result == null ? Outcome.UNKNOWN : result;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return Outcome.UNKNOWN;
        } catch (ExecutionException | TimeoutException error) {
            // Binder cannot reliably be cancelled. Keep the single in-flight slot occupied.
            return Outcome.UNKNOWN;
        }
    }
}
