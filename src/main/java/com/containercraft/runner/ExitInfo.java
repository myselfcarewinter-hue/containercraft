package com.containercraft.runner;

import java.time.Duration;
import java.time.Instant;

/**
 * Immutable facts about how one run of a workload ended.
 *
 * <p><b>Why {@code stopRequested} exists:</b> the exit code alone cannot tell "we stopped it" from
 * "it crashed". On Linux/macOS a process ended by our own {@code destroy()} (SIGTERM) usually
 * reports exit code 143, and {@code destroyForcibly()} (SIGKILL) reports 137. On Windows both
 * usually report 1. Those look exactly like crashes. So the runner records whether
 * <em>ContainerCraft asked</em> for the stop, and the recovery logic must look at that flag first.
 * This is the foundation for spec constraint 7 ("exit callbacks must not overwrite STOPPED").
 *
 * @param instanceId    the instance that exited
 * @param pid           OS process id, or -1 for simulated workloads
 * @param exitCode      process exit status as reported by the OS (or by the simulator)
 * @param stopRequested true if ContainerCraft deliberately stopped this instance
 * @param startedAt     when the run started
 * @param exitedAt      when the exit was observed
 */
public record ExitInfo(String instanceId,
                       long pid,
                       int exitCode,
                       boolean stopRequested,
                       Instant startedAt,
                       Instant exitedAt) {

    /** Ended without ContainerCraft asking it to (a crash, or a normal "finished" exit). */
    public boolean isUnexpected() {
        return !stopRequested;
    }

    /** Ended unexpectedly <em>and</em> with a non-zero status. Used by OnFailureRestart in Phase 3. */
    public boolean isFailure() {
        return !stopRequested && exitCode != 0;
    }

    public Duration uptime() {
        return Duration.between(startedAt, exitedAt);
    }
}
