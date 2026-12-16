package com.containercraft.util;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@link TaskScheduler} backed by a <b>single-threaded</b> {@link ScheduledExecutorService}: the
 * "control loop" thread.
 *
 * <p>Single thread on purpose: every automatic action (restart decisions, scheduled restarts,
 * health checks, reconciliation) runs on this one thread, one after another. Two automatic actions
 * can therefore never race with each other (risk B5 in docs/00-SPEC-REVIEW.md). Races with the user
 * (CLI thread) are handled by the per-instance and per-workload locks.
 *
 * <p>Every task is wrapped so that an exception is printed instead of silently cancelling a
 * repeating task (a plain {@code ScheduledExecutorService} stops repeating a task after it throws).
 *
 * <p>After {@link #close()} new tasks are ignored; this is how shutdown stops all automatic
 * restarts before the processes are stopped.
 */
public final class RealTaskScheduler implements TaskScheduler, AutoCloseable {

    private final ScheduledExecutorService executor;

    public RealTaskScheduler(String threadName) {
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, threadName);
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public Cancellable schedule(Duration delay, Runnable task) {
        try {
            ScheduledFuture<?> f = executor.schedule(safe(task), Math.max(0, delay.toMillis()), TimeUnit.MILLISECONDS);
            return () -> f.cancel(false);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return Cancellable.NONE;                           // closed: shutting down
        }
    }

    @Override
    public Cancellable scheduleRepeating(Duration period, Runnable task) {
        try {
            long ms = Math.max(1, period.toMillis());
            ScheduledFuture<?> f = executor.scheduleWithFixedDelay(safe(task), ms, ms, TimeUnit.MILLISECONDS);
            return () -> f.cancel(false);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return Cancellable.NONE;
        }
    }

    private static Runnable safe(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                System.err.println("[containercraft] control task failed: " + e);
                e.printStackTrace();
            }
        };
    }

    /** Waits until every task submitted so far (and due now) has run. Used by tests. */
    public void drain() throws InterruptedException {
        try {
            executor.submit(() -> { }).get(10, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Stops the control thread; scheduled but not yet started tasks are dropped. Idempotent. */
    @Override
    public void close() {
        executor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
