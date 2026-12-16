package com.containercraft.control;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventLog;
import com.containercraft.events.EventType;
import com.containercraft.events.StateProjection;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.Incident;
import com.containercraft.model.InstanceView;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 6 in real mode: real child processes produce a persistent, ordered event log; incidents and
 * instance states are computed from it; the log survives a restart of ContainerCraft.
 */
class EventsRealProcessTest {

    private Path dataDir;
    private OrchestrationService service;

    @BeforeEach
    void setUp() throws IOException {
        dataDir = Files.createTempDirectory("cc-events-test");
        service = OrchestrationService.create(dataDir);
        service.startSupervision(new OrchestrationService.Settings(Duration.ofMillis(500), Duration.ofMillis(200)));
    }

    @AfterEach
    void tearDown() throws IOException {
        service.close();
        TestFiles.deleteRecursively(dataDir);
    }

    private void await(String name, Predicate<InstanceView> condition, String what) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.test(service.status(name).instances().get(0))) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what + "; now "
                        + service.status(name).instances().get(0));
            }
            Thread.sleep(20);
        }
    }

    private List<DomainEvent> logged() throws IOException {
        return EventLog.read(dataDir.resolve("events.jsonl")).stream().map(EventLog.Stored::event).toList();
    }

    @Test
    void aCrashLoopOfARealProcessIsRecordedAndBecomesOneIncident() throws Exception {
        // Exits with code 3 after 300 ms; backoff gives up after 2 restarts.
        service.deploy(WorkloadConfig.builder("crasher").command(JavaCommand.of("exit", "3", "300"))
                .restartStrategy("backoff:initial=200ms,max=1s,attempts=2").build());
        await("crasher", v -> v.state() == CRASH_LOOP, "crash loop");
        service.stop("crasher");

        List<DomainEvent> events = logged();
        assertEquals(EventType.WORKLOAD_CREATED, events.get(0).type());
        assertEquals("backoff:initial=200ms,max=1s,attempts=2", events.get(0).data().get("strategy"));

        // Per instance, each event continues where the previous one ended: nothing lost, true order.
        Map<String, LifecycleState> last = new HashMap<>();
        for (DomainEvent e : events) {
            if (e.type().isLifecycle()) {
                assertEquals(last.getOrDefault(e.instanceId(), PENDING), e.from().orElseThrow(), e.toString());
                last.put(e.instanceId(), e.to().orElseThrow());
            }
        }
        List<DomainEvent> crashes = events.stream().filter(e -> e.type() == EventType.PROCESS_CRASHED).toList();
        assertEquals(3, crashes.size(), "first run + 2 restarts");
        assertTrue(crashes.stream().allMatch(e -> "3".equals(e.data().get("exitCode"))));
        assertTrue(events.stream().anyMatch(e -> e.type() == EventType.PROCESS_STARTED && e.data().containsKey("pid")));
        assertTrue(events.stream().anyMatch(e -> e.type() == EventType.CRASH_LOOP_ENTERED));
        assertTrue(events.stream().anyMatch(e -> e.type() == EventType.WORKLOAD_STOPPED));

        Map<String, StateProjection.InstanceState> projected = StateProjection.project(events);
        InstanceView live = service.status("crasher").instances().get(0);
        assertEquals(live.state(), projected.get("crasher-1").state());
        assertEquals(live.runs(), projected.get("crasher-1").runs());
        assertEquals(live.restarts(), projected.get("crasher-1").restarts());

        List<Incident> incidents = service.incidents();
        assertEquals(1, incidents.size(), incidents.toString());
        Incident i = incidents.get(0);
        assertEquals(Incident.Kind.CRASH_LOOP, i.kind());
        assertEquals(Incident.Status.ABANDONED, i.status(), "stopped while in CRASH_LOOP");
        assertEquals("crash (exit code 3)", i.cause());
        assertEquals(3, i.failures());
        assertEquals(2, i.restartAttempts());
    }

    @Test
    void theLogContinuesAfterARestartOfContainerCraftAndADamagedTailIsRepaired() throws Exception {
        service.deploy(WorkloadConfig.builder("sleeper").command(JavaCommand.of("sleep", "60000")).build());
        await("sleeper", v -> v.state() == RUNNING, "running");
        service.close();
        long before = EventLog.read(dataDir.resolve("events.jsonl")).size();

        // Simulate a power cut during a write: half a line at the end.
        Files.writeString(dataDir.resolve("events.jsonl"), "{\"seq\":" + (before + 1) + ",\"crc\":\"0000",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        service = OrchestrationService.create(dataDir);
        RestoreReport report = service.restore(true);
        assertTrue(report.warnings().stream().anyMatch(w -> w.startsWith("event log: cut off a damaged last line")),
                report.warnings().toString());
        await("sleeper", v -> v.state() == RUNNING, "running again after restore");

        List<EventLog.Stored> all = EventLog.read(dataDir.resolve("events.jsonl"));
        for (int k = 0; k < all.size(); k++) {
            assertEquals(k + 1, all.get(k).seq(), "sequence continues without gaps");
        }
        assertTrue(all.size() > before);
        assertTrue(all.stream().anyMatch(s -> s.event().type() == EventType.WORKLOAD_RESTORED));
        assertTrue(all.stream().filter(s -> s.event().type() == EventType.PROCESS_STOPPED)
                .anyMatch(s -> s.event().data().get("reason").equals("shutdown")), "the first shutdown was recorded");
    }
}
