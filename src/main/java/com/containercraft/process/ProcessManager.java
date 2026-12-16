package com.containercraft.process;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.InstanceView;
import com.containercraft.model.ProcessIdentity;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.runner.ExitInfo;
import com.containercraft.runner.LaunchException;
import com.containercraft.runner.ProcessSnapshot;
import com.containercraft.runner.RunHandle;
import com.containercraft.runner.WorkloadRunner;
import com.containercraft.util.IdGenerator;
import com.containercraft.util.TimeProvider;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.containercraft.lifecycle.LifecycleState.*;

/**
 * Launches, tracks and stops instances through a {@link WorkloadRunner} (spec Module A), and turns
 * what the runner reports into lifecycle transitions.
 *
 * <p>It does not decide <em>whether</em> to restart after a crash ({@code RecoveryManager}) or
 * <em>how many</em> instances should exist ({@code ReconciliationEngine}). Those components call
 * {@link #relaunch} and {@link #launch}; this class only carries the actions out safely.
 *
 * <h2>Two ways to start a run</h2>
 * <ul>
 *   <li>{@link #launch}: a start the <b>user</b> (or reconciliation) asked for: STARTING -> RUNNING.
 *       It cancels any pending automatic restart and resets the strategy's memory.</li>
 *   <li>{@link #relaunch}: an <b>automatic</b> restart by the recovery manager:
 *       BACKOFF/CRASH_LOOP -> RESTARTING -> RUNNING. It only happens if the instance is still in the
 *       state and generation the restart was scheduled for.</li>
 * </ul>
 *
 * <h2>Concurrency</h2>
 * <ul>
 *   <li>A launch happens while holding the instance lock, so a stop cannot interleave with a start.</li>
 *   <li>A stop sets STOPPING under the lock, waits for the process <em>outside</em> the lock (it can
 *       take seconds), then sets STOPPED. An exit callback that arrives in between sees
 *       {@code stopRequested} (or STOPPING) and does nothing, so a deliberate stop is never turned
 *       into a failure (spec constraint 7).</li>
 *   <li>Every exit callback checks the run generation; callbacks for an older run are ignored.</li>
 *   <li>Listeners are notified after the lock is released (see {@link InstanceListener}).</li>
 * </ul>
 */
public final class ProcessManager {

    private final WorkloadRunner runner;
    private final TimeProvider time;
    private final IdGenerator ids;
    private final List<InstanceListener> listeners = new CopyOnWriteArrayList<>();

    public ProcessManager(WorkloadRunner runner, TimeProvider time, IdGenerator ids) {
        this.runner = Objects.requireNonNull(runner, "runner");
        this.time = Objects.requireNonNull(time, "time");
        this.ids = Objects.requireNonNull(ids, "ids");
    }

    public void addListener(InstanceListener l) {
        listeners.add(Objects.requireNonNull(l));
    }

    public WorkloadRunner runner() { return runner; }
    public TimeProvider time()     { return time; }

    /** Creates a new PENDING slot with the next unused id and adds it to the workload. */
    public ProcessInstance createInstance(Workload w) {
        ProcessInstance inst = new ProcessInstance(ids.nextInstanceId(w.name()), w.name());
        w.addInstance(inst);
        return inst;
    }

    /**
     * Starts a run that the user (or reconciliation) asked for
     * (PENDING / STOPPED / FAILED / EXITED / CRASH_LOOP -> STARTING -> RUNNING). A real process
     * counts as RUNNING as soon as the OS has created it; the health monitor checks it afterwards.
     *
     * @return true if a process was launched; false if the slot is busy (running, stopping, waiting
     *         for an automatic restart) or the launch failed (the slot is then FAILED)
     */
    public boolean launch(Workload w, ProcessInstance inst, String reason) {
        return startRun(w, inst, false, -1, reason);
    }

    /**
     * Carries out an automatic restart (BACKOFF / CRASH_LOOP -> RESTARTING -> RUNNING).
     *
     * @param expectedGeneration the generation the restart was scheduled for; if the instance was
     *                           restarted or stopped by hand meanwhile, nothing happens
     * @return true if a process was launched
     */
    public boolean relaunch(Workload w, ProcessInstance inst, long expectedGeneration, String reason) {
        return startRun(w, inst, true, expectedGeneration, reason);
    }

    private boolean startRun(Workload w, ProcessInstance inst, boolean automatic, long expectedGen, String reason) {
        WorkloadConfig cfg = w.config();
        List<StateChange> changes = new ArrayList<>();
        RunHandle started = null;
        long gen;
        synchronized (inst) {
            LifecycleState s = inst.state();
            if (automatic) {
                if (inst.generation() != expectedGen || (s != BACKOFF && s != CRASH_LOOP)) {
                    return false;                              // stopped or restarted by hand meanwhile
                }
                inst.currentStrategy().ifPresent(st -> st.onRestart(time.now()));
            } else if (!inst.canTransitionTo(STARTING)) {
                return false;
            }
            inst.cancelPendingRestart();
            if (!automatic) {
                inst.resetStrategy();                          // a manual start begins with a clean slate
            }
            changes.add(inst.transitionTo(automatic ? RESTARTING : STARTING, time.now(), reason));
            gen = inst.nextGeneration();
            Instant startedAt = time.now();
            try {
                RunHandle h = runner.start(cfg, inst.instanceId());
                ProcessIdentity identity = identityOf(h);
                inst.attach(h, identity, h.startedAt(), automatic);
                changes.add(inst.transitionTo(RUNNING, time.now(),
                        (automatic ? "restarted" : "started") + (identity == null ? "" : " pid=" + identity.pid())));
                started = h;
            } catch (LaunchException e) {
                inst.recordError(e.getMessage());
                // A failed launch is a failure with zero uptime, so restart strategies handle it too.
                inst.recordExit(new ExitInfo(inst.instanceId(), -1, -1, false, startedAt, time.now()));
                changes.add(inst.transitionTo(FAILED, time.now(), "launch failed: " + e.getMessage()));
            }
        }
        if (started != null) {
            // Registered outside the lock: if the process has already exited, the callback runs right
            // here on this thread, and must not run while we still hold the lock and notify listeners.
            started.onExit().thenAccept(exit -> onExit(inst, gen, exit));
        }
        publish(inst, changes);
        return started != null;
    }

    private static ProcessIdentity identityOf(RunHandle h) {
        if (h.pid().isEmpty()) {
            return null;                                       // simulated workload (Phase 4)
        }
        Instant osStart = h.snapshot().flatMap(ProcessSnapshot::startInstant).orElse(null);
        return new ProcessIdentity(h.pid().getAsLong(), osStart);
    }

    /** Called (on the runner's exit thread) when a run ends for any reason. */
    private void onExit(ProcessInstance inst, long gen, ExitInfo exit) {
        StateChange change;
        synchronized (inst) {
            if (inst.generation() != gen) {
                return;                                        // late callback from an older run
            }
            inst.recordExit(exit);
            inst.detach();
            LifecycleState s = inst.state();
            if (exit.stopRequested() || s == STOPPING || !s.hasProcess()) {
                return;                                        // deliberate stop: stop() owns the state
            }
            LifecycleState next = exit.exitCode() == 0 ? EXITED : FAILED;
            String cause = inst.takePendingCause().map(c -> c + ", ").orElse("");
            change = inst.transitionTo(next, time.now(), cause + "exit code " + exit.exitCode()
                    + " after " + exit.uptime().toMillis() + "ms");
        }
        publish(inst, List.of(change));
    }

    /**
     * Stops one instance deliberately and waits until its process has ended. Cancels a pending
     * automatic restart. Safe to call in any state; does nothing if already STOPPED or STOPPING.
     */
    public void stop(Workload w, ProcessInstance inst, String reason) {
        RunHandle h;
        List<StateChange> changes = new ArrayList<>();
        synchronized (inst) {
            inst.cancelPendingRestart();
            LifecycleState s = inst.state();
            if (s == STOPPED || s == STOPPING) {
                return;
            }
            h = inst.handle().orElse(null);
            if (s.hasProcess() && h != null) {
                changes.add(inst.transitionTo(STOPPING, time.now(), reason));
            } else {
                h = null;
                changes.add(inst.transitionTo(STOPPED, time.now(), reason));
            }
        }
        publish(inst, changes);
        if (h == null) {
            return;
        }

        ExitInfo exit = stopAndWait(h, w.config().stopGracePeriod());   // blocking, outside the lock

        StateChange done = null;
        synchronized (inst) {
            if (inst.state() == STOPPING) {
                inst.detach();
                inst.recordExit(exit);
                done = inst.transitionTo(STOPPED, time.now(), reason);
            }
        }
        if (done != null) {
            publish(inst, List.of(done));
        }
    }

    /** Calls {@link RunHandle#stop}; if this thread is interrupted, still finishes the stop. */
    private static ExitInfo stopAndWait(RunHandle h, Duration grace) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return h.stop(interrupted ? Duration.ZERO : grace);
                } catch (InterruptedException e) {
                    interrupted = true;                        // the flag is cleared; retry without grace
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Ends a running instance abruptly so that it counts as a <b>failure</b> (used by the health
     * monitor for a hung process). The exit callback then moves it to FAILED with {@code cause}
     * in the reason, and the restart strategy takes over. Does not block.
     *
     * @return false if there is no live process in this slot
     */
    public boolean kill(ProcessInstance inst, String cause) {
        RunHandle h;
        synchronized (inst) {
            h = inst.handle().orElse(null);
            if (h == null || !inst.state().hasProcess()) {
                return false;
            }
            inst.setPendingCause(cause);
        }
        h.kill();
        return true;
    }

    /** Manual restart: stop (if running), then start again in the same slot with a fresh strategy. */
    public boolean restart(Workload w, ProcessInstance inst, String reason) {
        stop(w, inst, reason);
        return launch(w, inst, reason);
    }

    /** Stops the instance and removes its slot from the workload. */
    public void remove(Workload w, ProcessInstance inst, String reason) {
        stop(w, inst, reason);
        w.removeInstance(inst.instanceId());
    }

    /**
     * Stops many instances in parallel (one virtual thread each), so N instances take about one
     * grace period, not N.
     */
    public void stopAll(Workload w, List<ProcessInstance> instances, String reason) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (ProcessInstance i : instances) {
                pool.submit(() -> stop(w, i, reason));
            }
        }                                                      // close() waits for all tasks
    }

    public List<InstanceView> views(Workload w) {
        Instant now = time.now();
        return w.instances().stream().map(i -> InstanceView.of(i, now)).toList();
    }

    /**
     * Performs a transition for a collaborator (RecoveryManager, HealthMonitor).
     * <b>The caller must hold the instance lock</b> and must pass the returned change to
     * {@link #publish} after releasing it.
     */
    public StateChange transition(ProcessInstance inst, LifecycleState to, String reason) {
        return inst.transitionTo(to, time.now(), reason);
    }

    /** Notifies listeners. Must be called <b>without</b> holding the instance lock. */
    public void publish(ProcessInstance inst, List<StateChange> changes) {
        for (StateChange c : changes) {
            for (InstanceListener l : listeners) {
                try {
                    l.onStateChanged(inst, c);
                } catch (RuntimeException e) {
                    // A broken listener must not break process supervision.
                    System.err.println("[containercraft] listener failed: " + e);
                }
            }
        }
    }
}
