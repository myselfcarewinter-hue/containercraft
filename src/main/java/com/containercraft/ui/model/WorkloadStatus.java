package com.containercraft.ui.model;

import com.containercraft.control.WorkloadView;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;

/**
 * One status for a whole workload, from its instances, for tables and headers: the worst problem
 * wins (crash loop, then failing, then unhealthy), otherwise running / starting / stopped. Pure.
 *
 * @param level how serious: GOOD, BUSY, IDLE, WARN or BAD
 * @param label the words shown, e.g. "Crash loop", "2 of 3 running"
 */
public record WorkloadStatus(Level level, String label) {

    public enum Level { GOOD, BUSY, IDLE, WARN, BAD }

    public static WorkloadStatus of(WorkloadView v) {
        int desired = v.config().desiredInstances();
        long up = v.running();
        if (v.stopped()) {
            return new WorkloadStatus(Level.IDLE, "Stopped");
        }
        if (has(v, LifecycleState.CRASH_LOOP)) {
            return new WorkloadStatus(Level.BAD, "Crash loop");
        }
        if (has(v, LifecycleState.FAILED)) {
            return new WorkloadStatus(Level.BAD, "Failing");
        }
        if (has(v, LifecycleState.UNHEALTHY)) {
            return new WorkloadStatus(Level.WARN, "Unhealthy");
        }
        if (desired == 0) {
            return new WorkloadStatus(Level.IDLE, "Scaled to 0");
        }
        if (up >= desired) {
            return new WorkloadStatus(Level.GOOD, "Running");
        }
        boolean restarting = v.instances().stream().map(InstanceView::state)
                .anyMatch(s -> s == LifecycleState.RESTARTING || s == LifecycleState.BACKOFF);
        return new WorkloadStatus(Level.BUSY, restarting ? "Restarting" : up + " of " + desired + " running");
    }

    private static boolean has(WorkloadView v, LifecycleState s) {
        return v.instances().stream().anyMatch(i -> i.state() == s);
    }
}
