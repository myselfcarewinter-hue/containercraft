package com.containercraft.runner;

import com.containercraft.config.WorkloadConfig;

/**
 * Abstraction over the <em>execution mechanism</em> (spec Module B).
 *
 * <p>Implementations:
 * <ul>
 *   <li>{@link OsProcessRunner} — launches real operating-system processes (Phase 1).</li>
 *   <li>{@code SimulatedRunner} — lightweight virtual workloads on a virtual clock (Phase 4).</li>
 * </ul>
 *
 * <p>A runner only knows how to start things and hand back a {@link RunHandle}. It does
 * <em>not</em> decide when to restart, how many instances to keep, or where to place them — those
 * are the jobs of RecoveryManager, ReconciliationEngine and Scheduler (single responsibility).
 */
public interface WorkloadRunner extends AutoCloseable {

    RunnerKind kind();

    /**
     * Starts one instance of the workload.
     *
     * @param config     what to run
     * @param instanceId unique id for this instance (e.g. {@code payment-service-2})
     * @return a handle for monitoring and stopping the instance
     * @throws LaunchException if the instance could not be started
     */
    RunHandle start(WorkloadConfig config, String instanceId) throws LaunchException;

    /** Stops every instance this runner started and releases its threads. Idempotent. */
    @Override
    void close();
}
