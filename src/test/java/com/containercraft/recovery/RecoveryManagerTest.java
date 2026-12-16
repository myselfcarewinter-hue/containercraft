package com.containercraft.recovery;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.process.ProcessManager;
import com.containercraft.process.ProcessRegistry;
import com.containercraft.runner.FakeRunner;
import com.containercraft.util.IdGenerator;
import com.containercraft.util.ManualScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RecoveryManager with a fake runner and a manual scheduler: no real processes, no real waiting.
 * Each test crashes a fake process and checks the lifecycle path and timing.
 */
class RecoveryManagerTest {

    private ManualScheduler clock;
    private FakeRunner runner;
    private ProcessManager pm;
    private ProcessRegistry registry;

    @BeforeEach
    void setUp() {
        clock = new ManualScheduler(Instant.parse("2026-12-09T10:00:00Z"));
        runner = new FakeRunner(clock);
        pm = new ProcessManager(runner, clock, new IdGenerator());
        registry = new ProcessRegistry();
        pm.addListener(new RecoveryManager(registry, pm, clock));
    }

    private ProcessInstance deploy(String strategy) {
        Workload w = new Workload(WorkloadConfig.builder("svc").command(List.of("fake")).restartStrategy(strategy).build());
        registry.register(w);
        ProcessInstance inst = pm.createInstance(w);
        assertTrue(pm.launch(w, inst, "test"));
        return inst;
    }

    private Workload svc() {
        return registry.get("svc");
    }

    private static List<LifecycleState> path(ProcessInstance inst) {
        return inst.history().stream().map(StateChange::to).toList();
    }

    @Test
    void crashIsRestartedAfterTheStrategyDelay() {
        ProcessInstance inst = deploy("always:delay=2s");
        runner.last().crash(1);
        assertEquals(FAILED, inst.state());                    // decision is made on the control thread
        clock.runDue();
        assertEquals(BACKOFF, inst.state());
        clock.advance(Duration.ofMillis(1999));
        assertEquals(BACKOFF, inst.state());                   // not yet
        clock.advance(Duration.ofMillis(1));
        assertEquals(RUNNING, inst.state());
        assertEquals(1, inst.restartCount());
        assertEquals(2, runner.started().size());
        assertEquals(List.of(STARTING, RUNNING, FAILED, BACKOFF, RESTARTING, RUNNING), path(inst));
    }

    @Test
    void backoffDelaysGrowAndThenGiveUpIntoCrashLoop() {
        ProcessInstance inst = deploy("backoff:initial=1s,max=8s,attempts=3");
        long[] expectedDelays = {1, 2, 4};
        for (long delay : expectedDelays) {
            runner.last().crash(1);
            clock.runDue();
            assertEquals(BACKOFF, inst.state());
            assertEquals(clock.now().plusSeconds(delay), inst.nextRetryAt().orElseThrow());
            clock.advance(Duration.ofSeconds(delay));
            assertEquals(RUNNING, inst.state());
        }
        runner.last().crash(1);
        clock.runDue();
        assertEquals(CRASH_LOOP, inst.state());
        assertTrue(inst.history().get(inst.history().size() - 1).reason().contains("gave up"));
        clock.advance(Duration.ofMinutes(10));
        assertEquals(CRASH_LOOP, inst.state());                // no more restarts
        assertEquals(4, runner.started().size());
    }

    @Test
    void manualStopDuringBackoffCancelsTheRestart() {
        ProcessInstance inst = deploy("always:delay=5s");
        runner.last().crash(1);
        clock.runDue();
        assertEquals(BACKOFF, inst.state());

        svc().setStopped(true);
        pm.stop(svc(), inst, "manual stop");
        assertEquals(STOPPED, inst.state());
        assertTrue(inst.nextRetryAt().isEmpty());

        clock.advance(Duration.ofMinutes(1));
        assertEquals(STOPPED, inst.state());                   // never auto-restarted
        assertEquals(1, runner.started().size());
    }

    @Test
    void stoppedWorkloadIsNeverRecovered() {
        ProcessInstance inst = deploy("always");
        svc().setStopped(true);                                // stop requested before the crash is handled
        runner.last().crash(1);
        clock.advance(Duration.ofMinutes(1));
        assertEquals(FAILED, inst.state());
        assertEquals(1, runner.started().size());
    }

    @Test
    void manualRestartMakesAnOldScheduledRestartHarmless() {
        ProcessInstance inst = deploy("always:delay=5s");
        runner.last().crash(1);
        clock.runDue();
        assertTrue(pm.restart(svc(), inst, "manual restart"));
        assertEquals(RUNNING, inst.state());
        clock.advance(Duration.ofSeconds(10));
        assertEquals(RUNNING, inst.state());
        assertEquals(2, runner.started().size());              // only the manual start, no duplicate
        assertEquals(0, inst.restartCount());
    }

    @Test
    void cleanExitUnderOnFailureIsNotRestarted() {
        ProcessInstance inst = deploy("on-failure");
        runner.last().finish();
        clock.advance(Duration.ofMinutes(1));
        assertEquals(EXITED, inst.state());
        assertEquals(1, runner.started().size());
    }

    @Test
    void launchFailureIsRetriedLikeACrash() {
        ProcessInstance inst = deploy("always:delay=1s");
        runner.failNextLaunches(1);
        runner.last().crash(1);
        clock.advance(Duration.ofSeconds(1));                  // restart attempt fails -> FAILED -> BACKOFF
        assertEquals(BACKOFF, inst.state());
        assertTrue(inst.lastError().isPresent() || inst.history().stream()
                .anyMatch(c -> c.reason().startsWith("launch failed")));
        clock.advance(Duration.ofSeconds(1));
        assertEquals(RUNNING, inst.state());
    }

    @Test
    void circuitBreakerWaitsForCooldownThenTriesAgain() {
        ProcessInstance inst = deploy("circuit-breaker:threshold=2,window=60s,cooldown=30s,delay=1s");
        runner.last().crash(1);
        clock.advance(Duration.ofSeconds(1));
        assertEquals(RUNNING, inst.state());
        runner.last().crash(1);                                // 2nd failure in the window: opens
        clock.runDue();
        assertEquals(CRASH_LOOP, inst.state());
        assertEquals("OPEN", inst.currentStrategy().orElseThrow().stateSummary().substring(0, 4));
        clock.advance(Duration.ofSeconds(29));
        assertEquals(CRASH_LOOP, inst.state());
        clock.advance(Duration.ofSeconds(1));
        assertEquals(RUNNING, inst.state());                   // trial run (HALF_OPEN)
        assertFalse(inst.currentStrategy().orElseThrow().stateSummary().startsWith("OPEN"));
    }
}
