package com.containercraft.util;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Test double: a {@link TaskScheduler} and {@link TimeProvider} driven by the test. Nothing runs
 * until the test calls {@link #runDue()} or {@link #advance}; time only moves when the test says so.
 * Tests of restart timing therefore take no real time and always behave the same.
 * Single-threaded use only.
 */
public final class ManualScheduler implements TaskScheduler, TimeProvider {

    private static final class Task {
        final long seq;
        Instant due;
        final Duration period;                                 // null = one-shot
        final Runnable body;
        boolean cancelled;

        Task(long seq, Instant due, Duration period, Runnable body) {
            this.seq = seq;
            this.due = due;
            this.period = period;
            this.body = body;
        }
    }

    private Instant now;
    private long seq;
    private final List<Task> tasks = new ArrayList<>();

    public ManualScheduler(Instant start) {
        this.now = start;
    }

    @Override
    public Instant now() {
        return now;
    }

    @Override
    public Cancellable schedule(Duration delay, Runnable task) {
        Task t = new Task(seq++, now.plus(delay), null, task);
        tasks.add(t);
        return () -> t.cancelled = true;
    }

    @Override
    public Cancellable scheduleRepeating(Duration period, Runnable task) {
        Task t = new Task(seq++, now.plus(period), period, task);
        tasks.add(t);
        return () -> t.cancelled = true;
    }

    /** Runs every task that is due now (including tasks those tasks schedule for now). */
    public void runDue() {
        while (true) {
            Task next = tasks.stream().filter(t -> !t.cancelled && !t.due.isAfter(now))
                    .min(Comparator.comparing((Task t) -> t.due).thenComparingLong(t -> t.seq))
                    .orElse(null);
            if (next == null) {
                tasks.removeIf(t -> t.cancelled);
                return;
            }
            if (next.period == null) {
                tasks.remove(next);
            } else {
                next.due = next.due.plus(next.period);
            }
            next.body.run();
        }
    }

    /** Moves time forward step by step, running tasks at the moment they are due. */
    public void advance(Duration d) {
        Instant end = now.plus(d);
        runDue();
        while (true) {
            Instant nextDue = tasks.stream().filter(t -> !t.cancelled).map(t -> t.due)
                    .filter(due -> !due.isAfter(end)).min(Comparator.naturalOrder()).orElse(null);
            if (nextDue == null) {
                break;
            }
            now = nextDue.isAfter(now) ? nextDue : now;
            runDue();
        }
        now = end;
        runDue();
    }

    /** Number of pending (not cancelled) one-shot tasks. */
    public long pendingOneShots() {
        return tasks.stream().filter(t -> !t.cancelled && t.period == null).count();
    }
}
