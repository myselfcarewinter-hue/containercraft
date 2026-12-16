package com.containercraft.control;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.process.ProcessManager;
import com.containercraft.process.ProcessRegistry;
import com.containercraft.util.TaskScheduler;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Kubernetes-style desired-state loop (spec Module E).
 *
 * <p>Every period, for each workload, it compares the desired instance count with the instances
 * that are <em>accounted for</em>: every slot that is not STOPPED (running, starting, unhealthy,
 * waiting in BACKOFF, in CRASH_LOOP, finished EXITED, just FAILED). It then creates missing
 * instances, starts unused stopped slots, or removes extra ones.
 *
 * <ul>
 *   <li><b>No duplicate recovery:</b> an instance that the RecoveryManager is handling (FAILED,
 *       BACKOFF, RESTARTING, CRASH_LOOP) counts as present, so reconciliation never creates a second
 *       replacement for it and never overrides a strategy's decision to give up.</li>
 *   <li><b>Manual stop and deletion respected:</b> stopped workloads are skipped; a removed workload
 *       is no longer in the registry.</li>
 *   <li><b>No races:</b> it runs on the single control thread, and per workload it only proceeds if
 *       it gets the workload lock with {@code tryLock()}. If the user is deploying, scaling or
 *       stopping that workload right now, the pass skips it and the next pass catches up.</li>
 *   <li><b>Unhealthy instances</b> are detected by the {@code HealthMonitor}, which runs on the same
 *       control thread; recovery of crashed ones is the RecoveryManager's job.</li>
 * </ul>
 * {@link #plan} is a pure function, so it can be unit-tested without processes.
 */
public final class ReconciliationEngine {

    /** One step of a reconcile plan. {@code instanceId} is null for CREATE. */
    public record Action(Kind kind, String workload, String instanceId) {
        public enum Kind { CREATE, START_EXISTING, REMOVE }

        @Override
        public String toString() {
            return kind + " " + (instanceId == null ? "new instance of " + workload : instanceId);
        }
    }

    private final ProcessRegistry registry;
    private final ProcessManager pm;

    public ReconciliationEngine(ProcessRegistry registry, ProcessManager pm) {
        this.registry = Objects.requireNonNull(registry);
        this.pm = Objects.requireNonNull(pm);
    }

    /** Computes what must change for one workload. Changes nothing. */
    public static List<Action> plan(Workload w) {
        List<Action> actions = new ArrayList<>();
        if (w.isStopped()) {
            return actions;
        }
        int desired = w.config().desiredInstances();
        List<ProcessInstance> accounted = new ArrayList<>();
        List<ProcessInstance> stoppedSlots = new ArrayList<>();
        for (ProcessInstance i : w.instances()) {
            if (i.state() == LifecycleState.STOPPED) {
                stoppedSlots.add(i);
            } else {
                accounted.add(i);
            }
        }
        int missing = desired - accounted.size();
        for (ProcessInstance slot : stoppedSlots) {
            if (missing > 0) {
                actions.add(new Action(Action.Kind.START_EXISTING, w.name(), slot.instanceId()));
                missing--;
            } else {
                actions.add(new Action(Action.Kind.REMOVE, w.name(), slot.instanceId()));  // unused stopped slot
            }
        }
        for (int k = 0; k < missing; k++) {
            actions.add(new Action(Action.Kind.CREATE, w.name(), null));
        }
        for (int k = accounted.size() - 1; k >= desired; k--) {
            actions.add(new Action(Action.Kind.REMOVE, w.name(), accounted.get(k).instanceId()));  // highest first
        }
        return actions;
    }

    /** Runs one pass over all workloads. Returns the actions taken (empty if all is as desired). */
    public List<Action> reconcileOnce() {
        List<Action> taken = new ArrayList<>();
        for (Workload w : registry.all()) {
            if (!w.lock().tryLock()) {
                continue;                                      // the user is changing it right now
            }
            try {
                if (registry.find(w.name()).orElse(null) != w) {
                    continue;                                  // removed after we listed it
                }
                for (Action a : plan(w)) {
                    apply(w, a);
                    taken.add(a);
                }
            } finally {
                w.lock().unlock();
            }
        }
        return taken;
    }

    private void apply(Workload w, Action a) {
        String why = "reconcile: desired " + w.config().desiredInstances();
        switch (a.kind()) {
            case CREATE -> pm.launch(w, pm.createInstance(w), why);
            case START_EXISTING -> w.instance(a.instanceId()).ifPresent(i -> pm.launch(w, i, why));
            case REMOVE -> w.instance(a.instanceId()).ifPresent(i -> pm.remove(w, i, why));
        }
    }

    /** Starts the periodic loop on the control thread. */
    public TaskScheduler.Cancellable start(TaskScheduler scheduler, Duration period) {
        return scheduler.scheduleRepeating(period, this::reconcileOnce);
    }
}
