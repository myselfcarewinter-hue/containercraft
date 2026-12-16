package com.containercraft.simulation;

import com.containercraft.util.TaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.PriorityQueue;

/**
 * Deterministic, single-threaded discrete-event simulator (decision 7, risk B2).
 *
 * <p><b>How it works:</b> every future action is an entry (time, sequence number, action) in a
 * priority queue. {@link #runUntil} repeatedly takes the earliest entry, moves the
 * {@link VirtualClock} to its time and runs it. The action may schedule new entries. Entries with
 * the same time run in the order they were scheduled (the sequence number breaks ties), so the same
 * inputs always give the same order of events. There are no threads, no real sleeping, and no
 * randomness except the seeded randomness of the failure models.
 *
 * <p><b>Why it implements {@link TaskScheduler}:</b> the RecoveryManager and ReconciliationEngine
 * from Phase 3 schedule their timers through that interface. Handing them this engine instead of
 * the real control thread makes them run on virtual time without any change to their code.
 *
 * <p><b>Scale:</b> 10,000 virtual workloads cost about 10,000 queue entries, not 10,000 threads
 * (spec: "no dedicated thread for every workload").
 *
 * <p><b>Thread rule:</b> the engine must only be used from the thread that created it. Using it
 * from another thread throws {@link IllegalStateException}, because that would break determinism.
 */
public final class SimulationEngine implements TaskScheduler {

    private static final class Entry implements Comparable<Entry> {
        final Instant time;
        final long seq;
        final Runnable action;
        boolean cancelled;

        Entry(Instant time, long seq, Runnable action) {
            this.time = time;
            this.seq = seq;
            this.action = action;
        }

        @Override
        public int compareTo(Entry o) {
            int c = time.compareTo(o.time);
            return c != 0 ? c : Long.compare(seq, o.seq);
        }
    }

    private final VirtualClock clock;
    private final PriorityQueue<Entry> queue = new PriorityQueue<>();
    private final Thread owner = Thread.currentThread();
    private long nextSeq;
    private long processed;
    private int live;                                          // entries not cancelled and not run

    public SimulationEngine(VirtualClock clock) {
        this.clock = clock;
    }

    public VirtualClock clock() {
        return clock;
    }

    /** Runs {@code task} at virtual time now + {@code delay} (a negative delay counts as zero). */
    @Override
    public Cancellable schedule(Duration delay, Runnable task) {
        checkThread();
        Duration d = delay.isNegative() ? Duration.ZERO : delay;
        Entry e = new Entry(clock.now().plus(d), nextSeq++, task);
        queue.add(e);
        live++;
        return () -> {
            if (!e.cancelled) {
                e.cancelled = true;
                live--;
            }
        };
    }

    /** Runs {@code task} at an absolute virtual time; a time in the past means "now". */
    public Cancellable scheduleAt(Instant at, Runnable task) {
        return schedule(Duration.between(clock.now(), at), task);
    }

    /** Runs {@code task} every {@code period}; the first run is one period from now. */
    @Override
    public Cancellable scheduleRepeating(Duration period, Runnable task) {
        if (period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("period must be > 0, was " + period);
        }
        RepeatingTask r = new RepeatingTask(period, task);
        r.next = schedule(period, r);
        return r::cancel;
    }

    /** A repeating task re-schedules itself after every run, until cancelled. */
    private final class RepeatingTask implements Runnable {
        final Duration period;
        final Runnable body;
        Cancellable next = Cancellable.NONE;
        boolean cancelled;

        RepeatingTask(Duration period, Runnable body) {
            this.period = period;
            this.body = body;
        }

        @Override
        public void run() {
            if (cancelled) {
                return;
            }
            next = schedule(period, this);                     // schedule first: body may cancel us
            body.run();
        }

        void cancel() {
            cancelled = true;
            next.cancel();
        }
    }

    /**
     * Processes every event whose time is at or before {@code end}, in order, then sets the clock
     * to {@code end}. Events that an action schedules for a time up to {@code end} run as well.
     */
    public void runUntil(Instant end) {
        checkThread();
        if (end.isBefore(clock.now())) {
            throw new IllegalArgumentException("end " + end + " is before now " + clock.now());
        }
        while (!queue.isEmpty() && !queue.peek().time.isAfter(end)) {
            Entry e = queue.poll();
            if (e.cancelled) {
                continue;
            }
            e.cancelled = true;                                // a late cancel() of a run entry is a no-op
            live--;
            clock.advanceTo(e.time);
            e.action.run();
            processed++;
        }
        clock.advanceTo(end);
    }

    /** {@link #runUntil} now + {@code d}. */
    public void runFor(Duration d) {
        runUntil(clock.now().plus(d));
    }

    /** Number of events executed so far. */
    public long processedEvents() {
        return processed;
    }

    /** Number of events waiting to run (cancelled ones are not counted). */
    public int pendingEvents() {
        return live;
    }

    private void checkThread() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("SimulationEngine is single-threaded; it was created on "
                    + owner.getName() + " but used from " + Thread.currentThread().getName());
        }
    }
}
