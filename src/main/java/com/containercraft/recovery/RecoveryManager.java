package com.containercraft.recovery;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.process.InstanceListener;
import com.containercraft.process.ProcessManager;
import com.containercraft.process.ProcessRegistry;
import com.containercraft.runner.ExitInfo;
import com.containercraft.util.TaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static com.containercraft.lifecycle.LifecycleState.*;

/**
 * Carries out restart decisions (spec Module D).
 *
 * <p>Composition: it <em>uses</em> one {@link RestartStrategy} per instance (Strategy pattern), a
 * {@link ProcessManager} to act, and a {@link TaskScheduler} to wait. It does not know whether the
 * scheduler is a real thread or (in Phase 4) a virtual clock.
 *
 * <h2>Flow</h2>
 * <ol>
 *   <li>It listens to lifecycle changes. When an instance becomes FAILED or EXITED it hands the
 *       work to the control thread (never blocking the process-exit thread).</li>
 *   <li>On the control thread, under the instance lock, it re-checks everything (still the same
 *       run? still FAILED/EXITED? workload not stopped by the user?), asks the strategy, and records
 *       the decision: BACKOFF + scheduled restart, CRASH_LOOP + scheduled retry, CRASH_LOOP for good,
 *       or nothing.</li>
 *   <li>When the delay is over, {@link ProcessManager#relaunch} restarts the instance, but only if
 *       it is still waiting in the same generation. A manual stop or restart in between wins.</li>
 * </ol>
 *
 * <p><b>Manual stop is respected twice:</b> a stopped workload is never asked about, and
 * {@code ProcessManager.stop} cancels a pending restart. The lifecycle table forbids STOPPED to
 * RESTARTING as a third line of defence (spec constraint 9).
 */
public final class RecoveryManager implements InstanceListener {

    private final ProcessRegistry registry;
    private final ProcessManager pm;
    private final TaskScheduler scheduler;

    public RecoveryManager(ProcessRegistry registry, ProcessManager pm, TaskScheduler scheduler) {
        this.registry = Objects.requireNonNull(registry);
        this.pm = Objects.requireNonNull(pm);
        this.scheduler = Objects.requireNonNull(scheduler);
    }

    @Override
    public void onStateChanged(ProcessInstance inst, StateChange change) {
        if (change.to() == FAILED || change.to() == EXITED) {
            long gen = inst.generation();
            scheduler.execute(() -> handleTermination(inst, gen));
        }
    }

    /** Runs on the control thread. Package-visible for tests. */
    void handleTermination(ProcessInstance inst, long gen) {
        Optional<Workload> found = registry.find(inst.workloadName())
                .filter(w -> w.instance(inst.instanceId()).orElse(null) == inst);
        if (found.isEmpty()) {
            return;                                            // workload removed or slot scaled away
        }
        Workload w = found.get();
        List<StateChange> changes = new ArrayList<>();
        synchronized (inst) {
            LifecycleState s = inst.state();
            if (inst.generation() != gen || (s != FAILED && s != EXITED) || w.isStopped()) {
                return;                                        // handled by hand meanwhile, or manual stop
            }
            ExitInfo exit = inst.lastExit().orElse(null);
            if (exit == null) {
                return;
            }
            RestartStrategy strategy = inst.strategy(() -> StrategyFactory.create(w.config().restartStrategy()));
            Instant now = pm.time().now();
            RestartDecision decision = strategy.decide(exit, now);
            String restartReason = "restart by " + strategy.name();
            switch (decision) {
                case RestartDecision.Restart r -> {
                    changes.add(pm.transition(inst, BACKOFF, r.reason()));
                    inst.setPendingRestart(
                            scheduler.schedule(r.delay(), () -> pm.relaunch(w, inst, gen, restartReason)),
                            now.plus(r.delay()));
                }
                case RestartDecision.Wait wt -> {
                    changes.add(pm.transition(inst, CRASH_LOOP, wt.reason()));
                    Duration wait = Duration.between(now, wt.until());
                    inst.setPendingRestart(
                            scheduler.schedule(wait.isNegative() ? Duration.ZERO : wait,
                                    () -> pm.relaunch(w, inst, gen, restartReason + " (cooldown over)")),
                            wt.until());
                }
                case RestartDecision.GiveUp g ->
                        changes.add(pm.transition(inst, CRASH_LOOP, g.reason() + "; use 'restart' to try again"));
                case RestartDecision.NoRestart n -> {
                    // The program finished and the strategy does not restart it: it stays EXITED.
                }
            }
        }
        pm.publish(inst, changes);
    }
}
