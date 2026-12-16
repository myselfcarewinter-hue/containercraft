package com.containercraft.persistence;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import com.containercraft.model.ProcessIdentity;

import java.time.Instant;
import java.util.Optional;

/**
 * Last known facts about one instance, saved in {@code process-records.json}.
 *
 * <p>Its main job is safety after a crash of ContainerCraft itself: the saved PID <em>and</em> OS
 * start time let the next run recognise a process it launched earlier (and that is still running
 * as an orphan) without ever mistaking an unrelated process that later got the same PID
 * (see {@link ProcessIdentity}).
 *
 * @param pid         -1 if the instance never ran
 * @param osStartTime OS-reported start time of that process; null if the OS did not report it
 * @param restarts    automatic restarts so far (Phase 3; 0 in Phase 2 files)
 */
public record ProcessRecord(String instanceId,
                            String workload,
                            LifecycleState state,
                            long pid,
                            Instant osStartTime,
                            int runs,
                            int restarts,
                            Integer lastExitCode,
                            String lastError) {

    public static ProcessRecord from(InstanceView v) {
        return new ProcessRecord(v.instanceId(), v.workload(), v.state(), v.pid(), v.osStartTime(),
                v.runs(), v.restarts(), v.lastExitCode(), v.lastError());
    }

    /** The saved process identity, if there is one. */
    public Optional<ProcessIdentity> identity() {
        return pid > 0 ? Optional.of(new ProcessIdentity(pid, osStartTime)) : Optional.empty();
    }
}
