package com.containercraft.health;

import com.containercraft.config.HealthCheckConfig;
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

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthMonitorTest {

    private ManualScheduler clock;
    private FakeRunner runner;
    private ProcessManager pm;
    private ProcessRegistry registry;
    private boolean healthy = true;
    private HealthMonitor monitor;

    /** TCP type so the monitor uses the fake checker below; threshold 2; first check after 5 s. */
    private static final HealthCheckConfig CHECK =
            new HealthCheckConfig(HealthCheckConfig.Type.TCP, 9999, Duration.ofSeconds(5), 2);

    @BeforeEach
    void setUp() {
        clock = new ManualScheduler(Instant.parse("2026-12-09T10:00:00Z"));
        runner = new FakeRunner(clock);
        pm = new ProcessManager(runner, clock, new IdGenerator());
        registry = new ProcessRegistry();
        pm.addListener(new RecoveryManager(registry, pm, clock));
        monitor = new HealthMonitor(registry, pm, type -> (handle, cfg) -> healthy && handle.isAlive());
    }

    private ProcessInstance deploy() {
        Workload w = new Workload(WorkloadConfig.builder("api").command(List.of("fake"))
                .restartStrategy("always:delay=1s").healthCheck(CHECK).build());
        registry.register(w);
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "test");
        return inst;
    }

    @Test
    void noChecksDuringTheInitialDelay() {
        ProcessInstance inst = deploy();
        healthy = false;
        clock.advance(Duration.ofSeconds(4));
        monitor.checkAll();
        monitor.checkAll();
        assertEquals(RUNNING, inst.state());
        assertEquals(0, inst.healthFailures());
    }

    @Test
    void failuresMakeItUnhealthyAndAPassMakesItRunningAgain() {
        ProcessInstance inst = deploy();
        clock.advance(Duration.ofSeconds(5));
        healthy = false;
        monitor.checkAll();
        assertEquals(RUNNING, inst.state());                   // 1 failure < threshold 2
        monitor.checkAll();
        assertEquals(UNHEALTHY, inst.state());
        healthy = true;
        monitor.checkAll();
        assertEquals(RUNNING, inst.state());
        assertEquals(0, inst.healthFailures());
    }

    @Test
    void stillFailingWhileUnhealthyKillsItAndTheStrategyRestartsIt() {
        ProcessInstance inst = deploy();
        clock.advance(Duration.ofSeconds(5));
        healthy = false;
        for (int i = 0; i < 4; i++) {                          // 2 -> UNHEALTHY, 4 -> kill
            monitor.checkAll();
        }
        assertTrue(runner.last().killed());
        assertEquals(FAILED, inst.state());
        assertTrue(inst.history().get(inst.history().size() - 1).reason().startsWith("health check failed"));

        healthy = true;
        clock.advance(Duration.ofSeconds(1));                  // recovery: BACKOFF 1 s -> RESTARTING -> RUNNING
        assertEquals(RUNNING, inst.state());
        assertEquals(1, inst.restartCount());
        assertEquals(0, inst.healthFailures());
    }

    @Test
    void tcpCheckerSeesAnOpenAndAClosedPort() throws IOException {
        TcpHealthChecker tcp = new TcpHealthChecker(Duration.ofMillis(500));
        Workload w = new Workload(WorkloadConfig.builder("x").command(List.of("fake")).build());
        registry.register(w);
        ProcessInstance inst = pm.createInstance(w);
        pm.launch(w, inst, "test");
        var handle = inst.handle().orElseThrow();
        int port;
        try (ServerSocket server = new ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())) {
            port = server.getLocalPort();
            assertTrue(tcp.isHealthy(handle, HealthCheckConfig.tcp(port)));
        }
        assertFalse(tcp.isHealthy(handle, HealthCheckConfig.tcp(port)));   // nobody listens any more
    }

    @Test
    void healthCheckSpecParsing() {
        assertEquals(HealthCheckConfig.ALIVE, HealthCheckConfig.parse("alive"));
        assertEquals("tcp:8080", HealthCheckConfig.parse("tcp:8080").spec());
        assertThrows(IllegalArgumentException.class, () -> HealthCheckConfig.parse("tcp:0"));
        assertThrows(IllegalArgumentException.class, () -> HealthCheckConfig.parse("http:80"));
    }
}
