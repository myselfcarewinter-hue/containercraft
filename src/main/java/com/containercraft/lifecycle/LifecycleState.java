package com.containercraft.lifecycle;

/**
 * Lifecycle states of one process instance (spec Module C).
 *
 * <pre>
 *  PENDING ─► STARTING ─► RUNNING ─► FAILED ─► BACKOFF ─► RESTARTING ─► RUNNING
 *                            │  ▲       │                     ▲
 *                            ▼  │       └──► CRASH_LOOP ──────┘
 *                         UNHEALTHY
 *  any live state ─► STOPPING ─► STOPPED      (manual stop: never restarted automatically)
 * </pre>
 *
 * <p>{@code EXITED} is one state more than the spec's suggested list. It means the process ended
 * <em>by itself with exit code 0</em>. Without it, a finished batch job would have to be shown as
 * FAILED, which is wrong.
 *
 * <p>Phase 2 uses PENDING, STARTING, RUNNING, FAILED, EXITED, STOPPING and STOPPED. UNHEALTHY,
 * BACKOFF, RESTARTING and CRASH_LOOP are defined now (so the table is complete and tested) and are
 * used by the recovery and health-check code of Phase 3.
 */
public enum LifecycleState {
    PENDING,
    STARTING,
    RUNNING,
    UNHEALTHY,
    FAILED,
    EXITED,
    BACKOFF,
    RESTARTING,
    CRASH_LOOP,
    STOPPING,
    STOPPED;

    /** A process exists (or is being launched) in this state. */
    public boolean hasProcess() {
        return this == STARTING || this == RUNNING || this == UNHEALTHY || this == RESTARTING;
    }

    /** No process exists and none will be started unless someone asks (or Phase 3 recovery decides). */
    public boolean isDown() {
        return this == FAILED || this == EXITED || this == CRASH_LOOP || this == STOPPED || this == PENDING;
    }
}
