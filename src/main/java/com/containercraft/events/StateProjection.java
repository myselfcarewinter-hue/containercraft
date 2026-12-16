package com.containercraft.events;

import com.containercraft.lifecycle.LifecycleState;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Rebuilds the current state of every instance from events alone (decision 2: the event log is the
 * source of truth; process records are a projection of it).
 *
 * <p>For each instance: the last lifecycle state, the number of runs (successful launches) and of
 * automatic restarts (launches after RESTARTING), and the last exit code. These are the same numbers
 * the live {@code InstanceView} shows, and a test checks that both agree after a simulated run.
 * Instances of removed workloads are dropped.
 *
 * <p>{@code process-records.json} (Phase 2) is still written as a fast snapshot for restoring and
 * for finding orphan processes (it holds PID + start time); everything in it about states can be
 * recomputed from the log with this class.
 */
public final class StateProjection {

    /** Projected state of one instance. */
    public record InstanceState(String workload, String instanceId, LifecycleState state, int runs,
                                int restarts, Optional<Integer> lastExitCode) {
    }

    private StateProjection() {
    }

    public static Map<String, InstanceState> project(List<DomainEvent> events) {
        Map<String, InstanceState> m = new TreeMap<>();
        for (DomainEvent e : events) {
            if (e.type() == EventType.WORKLOAD_REMOVED) {
                m.values().removeIf(s -> s.workload().equals(e.workload()));
                continue;
            }
            if (!e.type().isLifecycle() || e.instanceId() == null) {
                continue;
            }
            InstanceState old = m.getOrDefault(e.instanceId(), new InstanceState(e.workload(), e.instanceId(),
                    LifecycleState.PENDING, 0, 0, Optional.empty()));
            LifecycleState to = e.to().orElseThrow();
            LifecycleState from = e.from().orElseThrow();
            boolean launched = to == LifecycleState.RUNNING
                    && (from == LifecycleState.STARTING || from == LifecycleState.RESTARTING);
            int runs = old.runs() + (launched ? 1 : 0);
            int restarts = old.restarts() + (launched && from == LifecycleState.RESTARTING ? 1 : 0);
            Optional<Integer> exit = e.get("exitCode").map(Integer::valueOf).or(old::lastExitCode);
            m.put(e.instanceId(), new InstanceState(e.workload(), e.instanceId(), to, runs, restarts, exit));
        }
        return m;
    }
}
