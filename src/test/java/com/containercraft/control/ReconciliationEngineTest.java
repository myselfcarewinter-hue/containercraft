package com.containercraft.control;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.process.ProcessManager;
import com.containercraft.process.ProcessRegistry;
import com.containercraft.recovery.RecoveryManager;
import com.containercraft.runner.FakeRunner;
import com.containercraft.util.IdGenerator;
import com.containercraft.util.ManualScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.containercraft.control.ReconciliationEngine.Action.Kind.*;
import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReconciliationEngineTest {

    private ManualScheduler clock;
    private FakeRunner runner;
    private ProcessManager pm;
    private ProcessRegistry registry;
    private ReconciliationEngine engine;

    @BeforeEach
    void setUp() {
        clock = new ManualScheduler(Instant.parse("2026-12-09T10:00:00Z"));
        runner = new FakeRunner(clock);
        pm = new ProcessManager(runner, clock, new IdGenerator());
        registry = new ProcessRegistry();
        pm.addListener(new RecoveryManager(registry, pm, clock));
        engine = new ReconciliationEngine(registry, pm);
    }

    private Workload workload(int desired, int running) {
        Workload w = new Workload(WorkloadConfig.builder("web").command(List.of("fake"))
                .desiredInstances(desired).restartStrategy("always:delay=10s").build());
        registry.register(w);
        for (int i = 0; i < running; i++) {
            pm.launch(w, pm.createInstance(w), "test");
        }
        return w;
    }

    private static List<ReconciliationEngine.Action.Kind> kinds(List<ReconciliationEngine.Action> actions) {
        return actions.stream().map(ReconciliationEngine.Action::kind).toList();
    }

    @Test
    void createsMissingInstances() {
        Workload w = workload(3, 1);
        assertEquals(List.of(CREATE, CREATE), kinds(ReconciliationEngine.plan(w)));
        engine.reconcileOnce();
        assertEquals(3, w.instances().size());
        assertTrue(w.instances().stream().allMatch(i -> i.state() == RUNNING));
        assertTrue(engine.reconcileOnce().isEmpty());          // second pass: nothing to do
    }

    @Test
    void removesExtraInstancesHighestFirst() {
        Workload w = workload(1, 3);
        List<ReconciliationEngine.Action> plan = ReconciliationEngine.plan(w);
        assertEquals(List.of("web-3", "web-2"), plan.stream().map(ReconciliationEngine.Action::instanceId).toList());
        engine.reconcileOnce();
        assertEquals(List.of("web-1"), w.instances().stream().map(ProcessInstance::instanceId).toList());
    }

    @Test
    void instanceInBackoffCountsAsPresentSoThereIsNoDuplicateRecovery() {
        Workload w = workload(1, 1);
        runner.last().crash(1);
        clock.runDue();
        assertEquals(BACKOFF, w.instances().get(0).state());
        assertTrue(engine.reconcileOnce().isEmpty());
        assertEquals(1, w.instances().size());
        assertEquals(1, runner.started().size());
    }

    @Test
    void stoppedSlotIsStartedAgainWhenTheWorkloadIsActive() {
        Workload w = workload(1, 1);
        ProcessInstance inst = w.instances().get(0);
        pm.stop(w, inst, "test");                              // e.g. stopped, but workload not marked stopped
        assertEquals(List.of(START_EXISTING), kinds(ReconciliationEngine.plan(w)));
        engine.reconcileOnce();
        assertEquals(RUNNING, inst.state());
    }

    @Test
    void stoppedWorkloadIsLeftAlone() {
        Workload w = workload(2, 0);
        w.setStopped(true);
        assertTrue(engine.reconcileOnce().isEmpty());
        assertTrue(w.instances().isEmpty());
    }

    @Test
    void workloadLockedByAUserActionIsSkipped() throws Exception {
        Workload w = workload(2, 0);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread user = new Thread(() -> {
            w.lock().lock();
            try {
                locked.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                w.lock().unlock();
            }
        });
        user.start();
        assertTrue(locked.await(5, TimeUnit.SECONDS));
        assertTrue(engine.reconcileOnce().isEmpty());          // skipped, no duplicates created
        release.countDown();
        user.join(5000);
        assertEquals(2, engine.reconcileOnce().size());        // the next pass catches up
    }
}
