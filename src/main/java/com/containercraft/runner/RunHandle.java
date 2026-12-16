package com.containercraft.runner;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;

/**
 * Control handle for <em>one running instance</em> of a workload, returned by
 * {@link WorkloadRunner#start}. Higher layers (ProcessManager, RecoveryManager) only ever talk to
 * this interface, so they work identically for real and simulated workloads (polymorphism).
 *
 * <p>Things that only exist for real processes (PID, OS snapshot, log files) are returned as
 * {@code Optional}, so simulated handles can honestly say "not applicable" instead of faking data.
 */
public interface RunHandle {

    String instanceId();

    String workloadName();

    RunnerKind kind();

    /** OS process id; empty for simulated workloads. */
    OptionalLong pid();

    Instant startedAt();

    /**
     * When the instance is ready to serve (added in Phase 5, used by the MetricsCollector to measure
     * downtime). A real process counts as ready as soon as it is started (the health monitor marks
     * it UNHEALTHY separately); a simulated run is ready after its modelled startup time.
     */
    default Instant readyAt() {
        return startedAt();
    }

    boolean isAlive();

    /**
     * Completes exactly once, when the instance terminates for any reason.
     * Returns a defensive copy: callers can attach callbacks but cannot complete it themselves.
     */
    CompletableFuture<ExitInfo> onExit();

    /**
     * Stops the instance: polite termination first, forced termination after {@code gracePeriod}.
     * Marks the exit as {@link ExitInfo#stopRequested() requested}. Blocks until the instance is gone.
     * Calling it on an already-exited instance just returns the existing {@link ExitInfo}.
     */
    ExitInfo stop(Duration gracePeriod) throws InterruptedException;

    /**
     * Ends the instance abruptly <b>without</b> marking the exit as requested (added in Phase 3), so
     * the exit is treated as a failure and the restart strategy runs. Used only by the health
     * monitor to end a hung instance, and only on handles ContainerCraft created. Does not block.
     */
    void kill();

    /** Current OS-reported information; empty for simulated workloads. */
    Optional<ProcessSnapshot> snapshot();

    Optional<Path> stdoutLog();

    Optional<Path> stderrLog();
}
