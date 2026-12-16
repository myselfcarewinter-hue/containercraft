package com.containercraft.control;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.model.InstanceView;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 5 in real mode: chaos-crash of a real child process (only with confirmation, only of an
 * instance ContainerCraft launched) and live metrics.
 */
class ChaosRealProcessTest {

    private Path dataDir;
    private OrchestrationService service;
    private final List<String> reasons = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        dataDir = Files.createTempDirectory("cc-chaos-test");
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
    void chaosCrashNeedsConfirmationThenEndsTheProcessAndTheStrategyRestartsIt() throws Exception {
        service.deploy(WorkloadConfig.builder("sleeper").command(JavaCommand.of("sleep", "60000"))
                .restartStrategy("always:delay=200ms").build());
        await("sleeper", v -> v.state() == RUNNING, "running");
        long pid = first("sleeper").pid();

        String dry = service.chaosCrash("sleeper-1", false);
        assertTrue(dry.contains("--confirm") && dry.contains("pid " + pid), dry);
        Thread.sleep(300);
        assertEquals(RUNNING, first("sleeper").state());
        assertEquals(pid, first("sleeper").pid(), "without --confirm nothing happens");

        String done = service.chaosCrash("sleeper-1", true);
        assertTrue(done.contains("ended sleeper-1"), done);
        await("sleeper", v -> v.restarts() >= 1 && v.state() == RUNNING, "automatic restart after the chaos crash");
        assertNotEquals(pid, first("sleeper").pid());
        assertTrue(reasons.stream().anyMatch(r -> r.startsWith("FAILED: chaos: process crash requested by user")),
                reasons.toString());

        WorkloadMetrics m = service.metrics("sleeper").get(0);
        assertEquals(1, m.failures());
        assertEquals(1, m.restarts());
        assertEquals(1, m.episodes());
        assertTrue(m.downtime().compareTo(Duration.ZERO) > 0, "it was down while waiting for the restart");
    }

    @Test
    void chaosCrashRefusesUnknownAndStoppedInstances() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> service.chaosCrash("nobody-1", true));
        service.deploy(WorkloadConfig.builder("sleeper").command(JavaCommand.of("sleep", "60000")).build());
        await("sleeper", v -> v.state() == RUNNING, "running");
        service.stop("sleeper");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.chaosCrash("sleeper-1", true));
        assertTrue(e.getMessage().contains("STOPPED"), e.getMessage());
    }
}
