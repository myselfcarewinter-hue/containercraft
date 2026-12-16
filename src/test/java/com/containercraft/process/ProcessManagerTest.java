package com.containercraft.process;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.InstanceView;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.runner.OsProcessRunner;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.IdGenerator;
import com.containercraft.util.TestFiles;
import com.containercraft.util.TimeProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Integration tests with real child processes (the portable Java {@code TestApp}). */
class ProcessManagerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private Path logRoot;
    private OsProcessRunner runner;
    private ProcessManager pm;
    private final List<StateChange> changes = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        logRoot = Files.createTempDirectory("cc-pm-test");
        runner = new OsProcessRunner(logRoot, TimeProvider.system());
        pm = new ProcessManager(runner, TimeProvider.system(), new IdGenerator());
        pm.addListener((inst, change) -> changes.add(change));
    }

    @AfterEach
    void tearDown() throws Exception {
        runner.close();
        TestFiles.deleteRecursively(logRoot);
    }

    private static Workload workload(String name, String... appArgs) {
        return new Workload(WorkloadConfig.builder(name).command(JavaCommand.of(appArgs))
                .stopGracePeriod(Duration.ofSeconds(2)).build());
    }

    /** Polls until the instance reaches {@code expected}, or fails after the timeout. */
    static void awaitState(ProcessInstance inst, LifecycleState expected) throws InterruptedException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (inst.state() != expected) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError(inst.instanceId() + " is " + inst.state() + ", expected " + expected);
            }
            Thread.sleep(20);
        }
    }

    @Test
    void launchMovesToRunningWithVerifiedIdentity() {
        Workload w = workload("sleeper", "sleep", "30000");
        ProcessInstance inst = pm.createInstance(w);
        assertEquals("sleeper-1", inst.instanceId());
        assertEquals(PENDING, inst.state());

        assertTrue(pm.launch(w, inst, "deploy"));

        assertEquals(RUNNING, inst.state());
        InstanceView v = pm.views(w).get(0);
        assertTrue(v.pid() > 0);
        assertEquals(1, v.runs());
        // The saved identity really points at the live OS process (PID + start time).
        assertTrue(inst.identity().orElseThrow().findLive().isPresent());
        assertEquals(List.of(PENDING, STARTING), List.of(changes.get(0).from(), changes.get(0).to()));
        assertEquals(RUNNING, changes.get(1).to());
    }

    @Test
    void crashMovesToFailedAndIsNotRestartedInPhase2() throws Exception {
        Workload w = workload("crasher", "exit", "3", "200");
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "deploy");

        awaitState(inst, FAILED);
        assertEquals(3, inst.lastExit().orElseThrow().exitCode());
        assertTrue(inst.handle().isEmpty());
        Thread.sleep(300);
        assertEquals(FAILED, inst.state());               // no automatic restart yet (Phase 3)
        assertEquals(1, inst.runCount());
    }

    @Test
    void exitCodeZeroMovesToExited() throws Exception {
        Workload w = workload("batch", "exit", "0", "100");
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "deploy");
        awaitState(inst, EXITED);
    }

    @Test
    void manualStopEndsInStoppedNotFailed() throws Exception {
        Workload w = workload("svc", "sleep", "30000");
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "deploy");
        long pid = pm.views(w).get(0).pid();

        pm.stop(w, inst, "manual stop");

        assertEquals(STOPPED, inst.state());
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        assertTrue(inst.lastExit().orElseThrow().stopRequested());
        // Give a late exit callback time to run: it must not overwrite STOPPED (constraint 7).
        Thread.sleep(300);
        assertEquals(STOPPED, inst.state());
        assertTrue(changes.stream().noneMatch(c -> c.to() == FAILED), "stop was reported as failure: " + changes);
    }

    @Test
    void restartAfterCrashUsesSameSlotAndCountsRuns() throws Exception {
        Workload w = workload("flaky", "exit", "1", "100");
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "deploy");
        awaitState(inst, FAILED);

        assertTrue(pm.restart(w, inst, "manual restart"));   // FAILED -> STOPPED -> STARTING -> RUNNING
        assertEquals(2, inst.runCount());
        awaitState(inst, FAILED);
        assertEquals("flaky-1", inst.instanceId());
    }

    @Test
    void lateExitFromOldRunDoesNotTouchNewRun() throws Exception {
        Workload w = workload("svc", "sleep", "30000");
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "deploy");
        long firstGen = inst.generation();

        pm.restart(w, inst, "manual restart");             // old run's exit callback fires during this
        Thread.sleep(300);

        assertEquals(RUNNING, inst.state());
        assertEquals(firstGen + 1, inst.generation());
        assertTrue(inst.handle().orElseThrow().isAlive());
    }

    @Test
    void launchFailureMovesToFailedWithError() {
        Workload w = new Workload(WorkloadConfig.builder("ghost")
                .command("this-program-does-not-exist-cc").build());
        ProcessInstance inst = pm.createInstance(w);

        assertFalse(pm.launch(w, inst, "deploy"));

        assertEquals(FAILED, inst.state());
        assertTrue(inst.lastError().orElseThrow().contains("failed to launch"));
        assertEquals(0, inst.runCount());
    }

    @Test
    void launchIsRefusedWhileRunning() {
        Workload w = workload("svc", "sleep", "30000");
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "deploy");
        assertFalse(pm.launch(w, inst, "again"));
        assertEquals(1, inst.runCount());
    }

    @Test
    void stopAllStopsInParallel() {
        Workload w = workload("many", "sleep", "30000");
        for (int i = 0; i < 3; i++) {
            pm.launch(w, pm.createInstance(w), "deploy");
        }
        pm.stopAll(w, w.instances(), "shutdown");
        assertTrue(w.instances().stream().allMatch(i -> i.state() == STOPPED));
        assertEquals(0, runner.liveCount());
    }

    @Test
    void stopOfFailedInstanceGoesStraightToStopped() throws Exception {
        Workload w = workload("crasher", "exit", "2", "50");
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "deploy");
        awaitState(inst, FAILED);
        pm.stop(w, inst, "manual stop");
        assertEquals(STOPPED, inst.state());
    }
}
