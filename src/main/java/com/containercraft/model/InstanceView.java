package com.containercraft.model;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.recovery.RestartStrategy;
import com.containercraft.runner.ExitInfo;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Immutable, read-only snapshot of one instance, for the CLI and for saving to disk. Readers get a
 * consistent picture (all fields taken under the instance lock) and can never change the live
 * {@link ProcessInstance}.
 *
 * @param pid           OS process id of the current or last run, or -1 if it never ran
 * @param osStartTime   OS-reported start time of that process (for identity checks), may be null
 * @param runs          how many times a process was started in this slot
 * @param restarts      how many of those were automatic restarts (Phase 3)
 * @param uptime        time since the current run started; null when no process is running
 * @param lastExitCode  exit code of the last finished run; null if none finished yet
 * @param lastError     launch error message, if the last start attempt failed; may be null
 * @param strategyState internal state of the restart strategy, e.g. "attempt 2/5" or "OPEN"; "" if none yet
 * @param nextRetryAt   when the next automatic restart is scheduled; null if none
 */
public record InstanceView(String instanceId,
                           String workload,
                           LifecycleState state,
                           long pid,
                           Instant osStartTime,
                           int runs,
                           int restarts,
                           Duration uptime,
                           Integer lastExitCode,
                           String lastError,
                           String strategyState,
                           Instant nextRetryAt) {

    public static InstanceView of(ProcessInstance i, Instant now) {
        synchronized (i) {
            LifecycleState s = i.state();
            Optional<ProcessIdentity> id = i.identity();
            Duration up = s.hasProcess()
                    ? i.lastStartedAt().map(t -> Duration.between(t, now)).orElse(null)
                    : null;
            return new InstanceView(i.instanceId(), i.workloadName(), s,
                    id.map(ProcessIdentity::pid).orElse(-1L),
                    id.map(ProcessIdentity::startInstant).orElse(null),
                    i.runCount(), i.restartCount(), up,
                    i.lastExit().map(ExitInfo::exitCode).orElse(null),
                    i.lastError().orElse(null),
                    i.currentStrategy().map(RestartStrategy::stateSummary).orElse(""),
                    i.nextRetryAt().orElse(null));
        }
    }
}
