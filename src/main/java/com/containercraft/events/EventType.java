package com.containercraft.events;

import com.containercraft.lifecycle.LifecycleState;

/**
 * Every kind of event ContainerCraft records (spec Module H).
 *
 * <p>Lifecycle events: every lifecycle change of an instance becomes exactly one event, so the
 * history of every instance can be rebuilt from the log. The type is chosen from the new state
 * (and, for RUNNING, from where it came from):
 * <pre>
 *   -> STARTING   PROCESS_STARTING        -> RUNNING from RESTARTING  RESTART_COMPLETED
 *   -> RUNNING    PROCESS_STARTED         -> RUNNING from UNHEALTHY   HEALTH_RECOVERED
 *   -> UNHEALTHY  HEALTH_CHECK_FAILED     -> FAILED                   PROCESS_CRASHED
 *   -> EXITED     PROCESS_EXITED          -> BACKOFF                  RESTART_REQUESTED
 *   -> RESTARTING RESTART_STARTED         -> CRASH_LOOP               CRASH_LOOP_ENTERED
 *   -> STOPPING   PROCESS_STOPPING        -> STOPPED                  PROCESS_STOPPED
 * </pre>
 * Workload events come from user actions; chaos and node events from the chaos injector.
 */
public enum EventType {
    // workload (user actions)
    WORKLOAD_CREATED,
    WORKLOAD_RESTORED,
    WORKLOAD_STOPPED,
    WORKLOAD_STARTED,
    WORKLOAD_RESTARTED,
    WORKLOAD_SCALED,
    WORKLOAD_REMOVED,
    STRATEGY_CHANGED,
    // instance lifecycle
    PROCESS_STARTING,
    PROCESS_STARTED,
    PROCESS_CRASHED,
    PROCESS_EXITED,
    HEALTH_CHECK_FAILED,
    HEALTH_RECOVERED,
    RESTART_REQUESTED,
    RESTART_STARTED,
    RESTART_COMPLETED,
    CRASH_LOOP_ENTERED,
    PROCESS_STOPPING,
    PROCESS_STOPPED,
    // chaos and simulated nodes
    CHAOS_INJECTED,
    RESOURCE_SPIKE,
    NODE_OVERLOADED,
    /** Written last when a simulation's events are saved: marks how long the run was observed. */
    SIMULATION_ENDED,
    // Phase 7: recommendations and the user's answer (audit trail of policy changes)
    RECOMMENDATION_MADE,
    RECOMMENDATION_APPROVED,
    RECOMMENDATION_REJECTED;

    /** The event type for a lifecycle change from {@code from} to {@code to}. */
    public static EventType forTransition(LifecycleState from, LifecycleState to) {
        return switch (to) {
            case STARTING -> PROCESS_STARTING;
            case RUNNING -> from == LifecycleState.RESTARTING ? RESTART_COMPLETED
                    : from == LifecycleState.UNHEALTHY ? HEALTH_RECOVERED : PROCESS_STARTED;
            case UNHEALTHY -> HEALTH_CHECK_FAILED;
            case FAILED -> PROCESS_CRASHED;
            case EXITED -> PROCESS_EXITED;
            case BACKOFF -> RESTART_REQUESTED;
            case RESTARTING -> RESTART_STARTED;
            case CRASH_LOOP -> CRASH_LOOP_ENTERED;
            case STOPPING -> PROCESS_STOPPING;
            case STOPPED -> PROCESS_STOPPED;
            case PENDING -> throw new IllegalArgumentException("no transition leads to PENDING");
        };
    }

    /** True for the lifecycle event types (those that carry "from" and "to" states). */
    public boolean isLifecycle() {
        return ordinal() >= PROCESS_STARTING.ordinal() && ordinal() <= PROCESS_STOPPED.ordinal();
    }
}
