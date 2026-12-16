package com.containercraft.control;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import com.containercraft.persistence.ProcessRecord;
import com.containercraft.persistence.ProcessRecordsFile;
import com.containercraft.persistence.WorkloadsFile;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end tests of the application service with real processes and real files. */
class OrchestrationServiceTest {

    private Path dataDir;
    private final List<OrchestrationService> services = new ArrayList<>();
    private final List<Process> strays = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        dataDir = Files.createTempDirectory("cc-service-test");
    }

    @AfterEach
    void tearDown() throws IOException {
        services.forEach(OrchestrationService::close);
        strays.forEach(Process::destroyForcibly);
        TestFiles.deleteRecursively(dataDir);
    }

    private OrchestrationService newService() {
        OrchestrationService s = OrchestrationService.create(dataDir);
        services.add(s);
        return s;
    }

    private static WorkloadConfig sleeper(String name, int instances) {
        return WorkloadConfig.builder(name).command(JavaCommand.of("sleep", "60000"))
                .desiredInstances(instances).stopGracePeriod(Duration.ofSeconds(2)).build();
    }

    private static List<LifecycleState> states(WorkloadView v) {
        return v.instances().stream().map(InstanceView::state).toList();
    }

    private static void awaitState(OrchestrationService s, String name, LifecycleState expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!states(s.status(name)).stream().allMatch(st -> st == expected)) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("states " + states(s.status(name)) + ", expected all " + expected);
            }
            Thread.sleep(20);
        }
    }

    @Test
    void deployStartsDesiredInstancesAndSavesIt() throws IOException {
        OrchestrationService s = newService();
        WorkloadView v = s.deploy(sleeper("web", 2));

        assertEquals(List.of(RUNNING, RUNNING), states(v));
        assertEquals(List.of("web-1", "web-2"), v.instances().stream().map(InstanceView::instanceId).toList());
        WorkloadsFile saved = s.store().loadWorkloads();
        assertEquals("web", saved.workloads().get(0).name());
        assertEquals(2L, saved.instanceCounters().get("web"));
        assertEquals(2, s.store().loadProcessRecords().records().size());
    }

    @Test
    void duplicateDeployIsRejected() {
        OrchestrationService s = newService();
        s.deploy(sleeper("web", 1));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> s.deploy(sleeper("web", 1)));
        assertTrue(e.getMessage().contains("already deployed"));
    }

    @Test
    void unknownWorkloadGivesClearError() {
        OrchestrationService s = newService();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> s.status("nope"));
        assertEquals("no workload named 'nope'", e.getMessage());
    }

    @Test
    void stopKeepsWorkloadDownAndStartBringsItBack() throws IOException {
        OrchestrationService s = newService();
        s.deploy(sleeper("web", 2));

        WorkloadView stopped = s.stop("web");
        assertTrue(stopped.stopped());
        assertEquals(List.of(STOPPED, STOPPED), states(stopped));
        assertTrue(s.store().loadWorkloads().workloads().get(0).stopped());

        WorkloadView started = s.start("web");
        assertFalse(started.stopped());
        assertEquals(List.of(RUNNING, RUNNING), states(started));
        assertEquals(List.of(2, 2), started.instances().stream().map(InstanceView::runs).toList());
    }

    @Test
    void scaleUpAndDown() {
        OrchestrationService s = newService();
        s.deploy(sleeper("web", 1));
        assertEquals(3, s.scale("web", 3).running());
        WorkloadView down = s.scale("web", 1);
        assertEquals(List.of("web-1"), down.instances().stream().map(InstanceView::instanceId).toList());
        assertEquals(1, down.config().desiredInstances());
        assertThrows(RuntimeException.class, () -> s.scale("web", -1));
    }

    @Test
    void restartGivesNewProcesses() {
        OrchestrationService s = newService();
        long before = s.deploy(sleeper("web", 1)).instances().get(0).pid();
        InstanceView after = s.restart("web").instances().get(0);
        assertEquals(RUNNING, after.state());
        assertTrue(after.pid() != before);
        assertEquals(2, after.runs());
    }

    @Test
    void cleanExitUnderOnFailureStaysExitedAndLogsAreReadable() throws Exception {
        // Phase 2 checked "stays down" with the default strategy. From Phase 3 the default ('always')
        // restarts it, so this test uses 'on-failure': exit code 0 is not a failure -> stays EXITED.
        OrchestrationService s = newService();
        s.deploy(WorkloadConfig.builder("echoer").command(JavaCommand.of("echo")).restartStrategy("on-failure").build());
        awaitState(s, "echoer", EXITED);
        assertEquals(List.of("hello-stdout"), s.logs("echoer", null, 10, false));
        assertTrue(s.logs("echoer", "echoer-1", 10, true).contains("hello-stderr"));
        assertThrows(IllegalArgumentException.class, () -> s.logs("echoer", "echoer-9", 10, false));
    }

    @Test
    void removeForgetsWorkload() throws IOException {
        OrchestrationService s = newService();
        long pid = s.deploy(sleeper("web", 1)).instances().get(0).pid();
        s.remove("web");
        assertTrue(s.list().isEmpty());
        assertTrue(s.store().loadWorkloads().workloads().isEmpty());
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }

    @Test
    void restoreAfterRestartBringsBackActiveWorkloadsOnlyAndNeverReusesIds() throws IOException {
        OrchestrationService first = newService();
        first.deploy(sleeper("web", 2));
        first.deploy(sleeper("worker", 1));
        first.stop("worker");
        first.close();                                     // like typing 'exit'

        OrchestrationService second = newService();
        RestoreReport r = second.restore(true);

        assertEquals(List.of("web", "worker"), r.workloads());
        assertEquals(List.of("web-3", "web-4"), r.started());          // ids continue after web-2
        assertEquals(List.of(RUNNING, RUNNING), states(second.status("web")));
        WorkloadView worker = second.status("worker");
        assertTrue(worker.stopped());                                  // manual stop survives restart
        assertTrue(worker.instances().isEmpty());
        assertTrue(r.orphansStopped().isEmpty());
        assertTrue(r.warnings().isEmpty(), r.warnings().toString());
    }

    @Test
    void restoreWithoutAutostartStartsNothing() throws IOException {
        OrchestrationService first = newService();
        first.deploy(sleeper("web", 1));
        first.close();
        OrchestrationService second = newService();
        RestoreReport r = second.restore(false);
        assertEquals(List.of("web"), r.workloads());
        assertTrue(r.started().isEmpty());
    }

    @Test
    void restoreStopsVerifiedOrphanButLeavesUnverifiableProcessAlone() throws Exception {
        // Two processes "left over from an earlier run": one record with PID + start time, one without.
        Process orphan = new ProcessBuilder(JavaCommand.of("sleep", "60000")).start();
        Process unverifiable = new ProcessBuilder(JavaCommand.of("sleep", "60000")).start();
        strays.add(orphan);
        strays.add(unverifiable);
        Instant orphanStart = orphan.toHandle().info().startInstant().orElseThrow();
        OrchestrationService s = newService();
        s.store().saveProcessRecords(new ProcessRecordsFile(1, Instant.now(), List.of(
                new ProcessRecord("old-1", "old", RUNNING, orphan.pid(), orphanStart, 1, 0, null, null),
                new ProcessRecord("old-2", "old", RUNNING, unverifiable.pid(), null, 1, 0, null, null))));

        RestoreReport r = s.restore(true);

        assertTrue(orphan.waitFor(10, TimeUnit.SECONDS), "verified orphan should have been stopped");
        assertEquals(List.of("old-1 (pid " + orphan.pid() + ")"), r.orphansStopped());
        assertTrue(unverifiable.isAlive(), "a process we cannot prove is ours must not be touched");
        assertEquals(1, r.warnings().size());
        assertTrue(r.warnings().get(0).contains("cannot prove it is ours"));
    }

    @Test
    void restoreIgnoresRecordWhosePidWasReused() throws Exception {
        // Same PID as a live process, but a different start time: that is NOT our process.
        Process other = new ProcessBuilder(JavaCommand.of("sleep", "60000")).start();
        strays.add(other);
        OrchestrationService s = newService();
        s.store().saveProcessRecords(new ProcessRecordsFile(1, Instant.now(), List.of(
                new ProcessRecord("old-1", "old", RUNNING, other.pid(), Instant.parse("2001-01-01T00:00:00Z"), 1, 0, null, null))));

        RestoreReport r = s.restore(true);

        assertTrue(r.orphansStopped().isEmpty());
        Thread.sleep(200);
        assertTrue(other.isAlive());
    }

    @Test
    void corruptWorkloadsFileStopsRestoreAndIsKept() throws IOException {
        Files.writeString(dataDir.resolve("workloads.json"), "not json");
        OrchestrationService s = newService();
        assertThrows(IOException.class, () -> s.restore(true));
        assertEquals("not json", Files.readString(dataDir.resolve("workloads.json")));
    }

    @Test
    void closeStopsEverythingAndIsIdempotent() {
        OrchestrationService s = newService();
        long pid = s.deploy(sleeper("web", 1)).instances().get(0).pid();
        s.close();
        s.close();
        assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
    }
}
