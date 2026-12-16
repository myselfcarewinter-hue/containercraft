package com.containercraft.control;

import com.containercraft.config.HealthCheckConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.model.InstanceView;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 3 end to end: real child processes, the real control thread, real files. Timings are short
 * (hundreds of milliseconds) and every wait has a timeout.
 */
class RecoveryIntegrationTest {

    private Path dataDir;
    private OrchestrationService service;
    private final List<String> reasons = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        dataDir = Files.createTempDirectory("cc-recovery-test");
        service = OrchestrationService.create(dataDir);
        service.addListener((inst, change) -> reasons.add(change.to() + ": " + change.reason()));
        service.startSupervision(new OrchestrationService.Settings(Duration.ofMillis(500), Duration.ofMillis(200)));
    }

    @AfterEach
    void tearDown() throws IOException {
        service.close();
        TestFiles.deleteRecursively(dataDir);
    }

    private InstanceView first(String name) {
        return service.status(name).instances().get(0);
    }

    private void await(String name, Predicate<InstanceView> condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.test(first(name))) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what + "; now " + first(name) + "; events " + reasons);
            }
            Thread.sleep(20);
        }
    }

    @Test
    void crashingProcessIsRestartedAndAManualStopEndsIt() throws Exception {
        service.deploy(WorkloadConfig.builder("flaky").command(JavaCommand.of("exit", "3", "300"))
                .restartStrategy("always:delay=200ms").build());
        await("flaky", v -> v.restarts() >= 2, "two automatic restarts");
        assertTrue(reasons.stream().anyMatch(r -> r.startsWith("FAILED: exit code 3")), reasons.toString());
        assertTrue(reasons.stream().anyMatch(r -> r.startsWith("BACKOFF")), reasons.toString());

        service.stop("flaky");
        assertEquals(STOPPED, first("flaky").state());
        int runs = first("flaky").runs();
        Thread.sleep(1500);                                    // longer than delay + one reconcile period
        assertEquals(STOPPED, first("flaky").state());
        assertEquals(runs, first("flaky").runs());             // never restarted after the manual stop
    }

    @Test
    void backoffGivesUpIntoCrashLoopAndReconcileDoesNotFightIt() throws Exception {
        service.deploy(WorkloadConfig.builder("broken").command(JavaCommand.of("exit", "1"))
                .restartStrategy("backoff:initial=100ms,max=200ms,attempts=2").build());
        await("broken", v -> v.state() == CRASH_LOOP, "CRASH_LOOP");
        assertEquals(2, first("broken").restarts());
        Thread.sleep(1200);                                    // two reconcile passes
        assertEquals(CRASH_LOOP, first("broken").state());
        assertEquals(1, service.status("broken").instances().size());
        assertTrue(service.reconcileNow().isEmpty());
    }

    @Test
    void hungServerIsDetectedByTcpHealthCheckKilledAndRestarted() throws Exception {
        int port;
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        HealthCheckConfig tcp = new HealthCheckConfig(HealthCheckConfig.Type.TCP, port, Duration.ofMillis(500), 2);
        service.deploy(WorkloadConfig.builder("api").command(JavaCommand.of("serve", Integer.toString(port), "1500"))
                .restartStrategy("always:delay=200ms").healthCheck(tcp).stopGracePeriod(Duration.ofSeconds(1)).build());

        await("api", v -> v.restarts() >= 1, "a restart after the health check kill");
        assertTrue(reasons.stream().anyMatch(r -> r.startsWith("UNHEALTHY: health check failed")), reasons.toString());
        assertTrue(reasons.stream().anyMatch(r -> r.startsWith("FAILED: health check failed")), reasons.toString());
    }

    @Test
    void setStrategyIsSavedAndInvalidStrategiesAreRejected() throws Exception {
        service.deploy(WorkloadConfig.builder("web").command(JavaCommand.of("sleep", "60000")).build());
        service.setStrategy("web", "backoff:max=10s");
        assertEquals("backoff:max=10s", service.status("web").config().restartStrategy());
        assertEquals("backoff:max=10s", service.store().loadWorkloads().workloads().get(0).restartStrategy());
        try {
            service.setStrategy("web", "sometimes");
            throw new AssertionError("expected rejection");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("unknown restart strategy"));
        }
    }
}
