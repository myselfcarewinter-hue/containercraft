package com.containercraft.model;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.lifecycle.StateMachine;
import com.containercraft.recovery.RestartStrategy;
import com.containercraft.runner.ExitInfo;
import com.containercraft.runner.RunHandle;
import com.containercraft.util.TaskScheduler;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * One <em>replica slot</em> of a workload, for example {@code payment-service-2}. The slot keeps its
 * id across restarts (like a PM2 process); each start of the program inside it is one "run".
 *
 * <p><b>Encapsulation:</b> fields are private and only {@code ProcessManager}, {@code RecoveryManager}
 * and {@code HealthMonitor} change them, always under the lock described below. Everyone else
 * reads through {@link InstanceView}, an immutable snapshot.
 *
 * <p><b>Locking rule:</b> every read-modify-write of an instance happens inside
 * {@code synchronized (instance)}. All methods here are {@code synchronized} on the same monitor,
 * so a caller holding the lock can call several of them atomically. This serializes the actors
 * that can touch one instance at the same moment: the CLI thread (stop/restart), the process-exit
 * thread, and the control thread (scheduled restarts, health checks, reconciliation). Risk B5.
 *
 * <p><b>Generation:</b> incremented on every launch. Callbacks (exit, scheduled restart, health
 * result) remember the generation they were created for and do nothing if it has changed, so a
 * late callback from an older run can never change a newer run (spec constraint 7).
 */
public final class ProcessInstance {

    private final String instanceId;
    private final String workloadName;
    private final StateMachine state = new StateMachine();

    private RunHandle handle;
    private ProcessIdentity identity;
    private long generation;
    private int runCount;
    private int restartCount;                                  // automatic restarts only (Phase 3)
    private ExitInfo lastExit;
    private Instant lastStartedAt;
    private String lastError;

    // Phase 3: recovery and health
    private RestartStrategy strategy;
    private TaskScheduler.Cancellable pendingRestart = TaskScheduler.Cancellable.NONE;
    private Instant nextRetryAt;
    private String pendingCause;
    private int healthFailures;

    public ProcessInstance(String instanceId, String workloadName) {
        this.instanceId = instanceId;
        this.workloadName = workloadName;
    }

    /** "payment-service-12" -> 12 (0 if there is no numeric suffix). Used for sorting. */
    public static int numberOf(String instanceId) {
        int dash = instanceId.lastIndexOf('-');
        try {
            return dash < 0 ? 0 : Integer.parseInt(instanceId.substring(dash + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public String instanceId()   { return instanceId; }
    public String workloadName() { return workloadName; }

    public synchronized LifecycleState state() { return state.current(); }
    public synchronized boolean canTransitionTo(LifecycleState to) { return state.canTransitionTo(to); }
    public synchronized StateChange transitionTo(LifecycleState to, Instant at, String reason) {
        return state.transitionTo(to, at, reason);
    }
    public synchronized List<StateChange> history() { return state.history(); }

    public synchronized long generation()     { return generation; }
    public synchronized long nextGeneration() { return ++generation; }

    public synchronized Optional<RunHandle> handle()          { return Optional.ofNullable(handle); }
    public synchronized Optional<ProcessIdentity> identity()  { return Optional.ofNullable(identity); }

    /** Records a successful launch. {@code automatic} is true for a restart by the recovery manager. */
    public synchronized void attach(RunHandle h, ProcessIdentity id, Instant startedAt, boolean automatic) {
        this.handle = h;
        this.identity = id;
        this.lastStartedAt = startedAt;
        this.lastError = null;
        this.healthFailures = 0;
        this.pendingCause = null;
        this.runCount++;
        if (automatic) {
            this.restartCount++;
        }
    }

    /** Forgets the handle once the process has ended (the identity is kept for the record). */
    public synchronized void detach() { this.handle = null; }

    public synchronized int runCount()                    { return runCount; }
    public synchronized int restartCount()                { return restartCount; }
    public synchronized Optional<ExitInfo> lastExit()     { return Optional.ofNullable(lastExit); }
    public synchronized void recordExit(ExitInfo e)       { this.lastExit = e; }
    public synchronized Optional<Instant> lastStartedAt() { return Optional.ofNullable(lastStartedAt); }
    public synchronized Optional<String> lastError()      { return Optional.ofNullable(lastError); }
    public synchronized void recordError(String error)    { this.lastError = error; }

    // ---------------------------------------------------------------- recovery (Phase 3)

    /** This instance's own strategy object, created on first use from the workload's config. */
    public synchronized RestartStrategy strategy(Supplier<RestartStrategy> factory) {
        if (strategy == null) {
            strategy = factory.get();
        }
        return strategy;
    }

    public synchronized Optional<RestartStrategy> currentStrategy() { return Optional.ofNullable(strategy); }

    /** Forgets strategy state (attempt counters, circuit state): after a manual start or a policy change. */
    public synchronized void resetStrategy() { this.strategy = null; }

    /** Remembers a scheduled automatic restart so it can be cancelled; replaces (cancels) any earlier one. */
    public synchronized void setPendingRestart(TaskScheduler.Cancellable task, Instant retryAt) {
        this.pendingRestart.cancel();
        this.pendingRestart = task;
        this.nextRetryAt = retryAt;
    }

    public synchronized void cancelPendingRestart() {
        pendingRestart.cancel();
        pendingRestart = TaskScheduler.Cancellable.NONE;
        nextRetryAt = null;
    }

    public synchronized Optional<Instant> nextRetryAt() { return Optional.ofNullable(nextRetryAt); }

    /** Why the next exit happens, if ContainerCraft caused it on purpose (health check kill). */
    public synchronized void setPendingCause(String cause) { this.pendingCause = cause; }

    public synchronized Optional<String> takePendingCause() {
        String c = pendingCause;
        pendingCause = null;
        return Optional.ofNullable(c);
    }

    // ---------------------------------------------------------------- health (Phase 3)

    public synchronized int healthFailures()          { return healthFailures; }
    public synchronized int recordHealthFailure()     { return ++healthFailures; }
    public synchronized void resetHealthFailures()    { healthFailures = 0; }

    @Override
    public String toString() {
        return instanceId + "[" + state() + "]";
    }
}
