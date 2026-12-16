package com.containercraft.health;

import com.containercraft.config.HealthCheckConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.process.ProcessManager;
import com.containercraft.process.ProcessRegistry;
import com.containercraft.runner.RunHandle;
import com.containercraft.util.TaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import static com.containercraft.lifecycle.LifecycleState.*;

/**
 * Runs health checks periodically on the control thread (detects unhealthy instances, spec Module E).
 * <ul>
 *   <li>{@code failureThreshold} failed checks in a row: RUNNING -> UNHEALTHY.</li>
 *   <li>A passing check: UNHEALTHY -> RUNNING.</li>
 *   <li>Still failing after the same number of checks again: the instance is ended with
 *       {@link ProcessManager#kill}; that counts as a failure, so its restart strategy handles it
 *       like any crash (the reason says "health check failed").</li>
 * </ul>
 * The check itself (a TCP connect can take up to its timeout) runs <em>without</em> the instance
 * lock, so a slow check never blocks a user's stop command.
 */
public final class HealthMonitor {

    private final ProcessRegistry registry;
    private final ProcessManager pm;
    private final Function<HealthCheckConfig.Type, HealthChecker> checkers;

    public HealthMonitor(ProcessRegistry registry, ProcessManager pm) {
        this(registry, pm, HealthChecker::forType);
    }

    /** Lets tests supply their own checkers. */
    public HealthMonitor(ProcessRegistry registry, ProcessManager pm,
                         Function<HealthCheckConfig.Type, HealthChecker> checkers) {
        this.registry = Objects.requireNonNull(registry);
        this.pm = Objects.requireNonNull(pm);
        this.checkers = Objects.requireNonNull(checkers);
    }

    public TaskScheduler.Cancellable start(TaskScheduler scheduler, Duration period) {
        return scheduler.scheduleRepeating(period, this::checkAll);
    }

    /** One round of checks over every running instance. */
    public void checkAll() {
        for (Workload w : registry.all()) {
            HealthCheckConfig cfg = w.config().healthCheck();
            HealthChecker checker = checkers.apply(cfg.type());
            for (ProcessInstance inst : w.instances()) {
                check(inst, cfg, checker);
            }
        }
    }

    private void check(ProcessInstance inst, HealthCheckConfig cfg, HealthChecker checker) {
        RunHandle h;
        long gen;
        Instant now = pm.time().now();
        synchronized (inst) {
            LifecycleState s = inst.state();
            h = inst.handle().orElse(null);
            gen = inst.generation();
            Instant started = inst.lastStartedAt().orElse(null);
            if (h == null || (s != RUNNING && s != UNHEALTHY) || started == null
                    || Duration.between(started, now).compareTo(cfg.initialDelay()) < 0) {
                return;
            }
        }

        boolean ok = checker.isHealthy(h, cfg);                // may block up to the TCP timeout

        List<StateChange> changes = new ArrayList<>();
        boolean kill = false;
        synchronized (inst) {
            LifecycleState s = inst.state();
            if (inst.generation() != gen || (s != RUNNING && s != UNHEALTHY)) {
                return;                                        // the run ended or was replaced meanwhile
            }
            if (ok) {
                inst.resetHealthFailures();
                if (s == UNHEALTHY) {
                    changes.add(pm.transition(inst, RUNNING, "health check passed (" + cfg.spec() + ")"));
                }
            } else {
                int n = inst.recordHealthFailure();
                if (s == RUNNING && n >= cfg.failureThreshold()) {
                    changes.add(pm.transition(inst, UNHEALTHY,
                            "health check failed " + n + "x in a row (" + cfg.spec() + ")"));
                } else if (s == UNHEALTHY && n >= 2 * cfg.failureThreshold()) {
                    kill = true;
                }
            }
        }
        pm.publish(inst, changes);
        if (kill) {
            pm.kill(inst, "health check failed (" + cfg.spec() + ")");
        }
    }
}
