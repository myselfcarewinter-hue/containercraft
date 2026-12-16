package com.containercraft.util;

import java.time.Duration;

/**
 * Runs tasks later. The automatic control logic (RecoveryManager, HealthMonitor,
 * ReconciliationEngine) talks only to this interface, never to threads directly.
 *
 * <p>Implementations:
 * <ul>
 *   <li>{@link RealTaskScheduler}: one thread with a {@code ScheduledExecutorService} (real mode).</li>
 *   <li>Phase 4: the discrete-event simulator, on a virtual clock.</li>
 *   <li>Tests: a manual scheduler whose time only moves when the test says so.</li>
 * </ul>
 * Because of this interface the same recovery code can later run inside the simulator, which is
 * what makes "replay this incident under another strategy" a fair comparison.
 */
public interface TaskScheduler {

    /** Runs {@code task} once after {@code delay}. */
    Cancellable schedule(Duration delay, Runnable task);

    /** Runs {@code task} every {@code period}; the first run is after one period. */
    Cancellable scheduleRepeating(Duration period, Runnable task);

    /** Runs {@code task} as soon as possible on the scheduler's own thread. */
    default void execute(Runnable task) {
        schedule(Duration.ZERO, task);
    }

    /** Handle for cancelling a scheduled task. Cancelling twice, or after it ran, is harmless. */
    @FunctionalInterface
    interface Cancellable {
        void cancel();

        Cancellable NONE = () -> { };
    }
}
