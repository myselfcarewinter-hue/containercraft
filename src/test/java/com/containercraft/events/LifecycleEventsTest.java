package com.containercraft.events;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.InstanceView;
import com.containercraft.model.ProcessInstance;
import com.containercraft.simulation.FailureModel;
import com.containercraft.simulation.SimulatedWorkload;
import com.containercraft.simulation.Simulation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.*;

/** Phase 6: lifecycle changes become events in true order, and state is rebuilt from events. */
class LifecycleEventsTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void eventTypesFollowTheTransition() {
        assertEquals(EventType.PROCESS_STARTED, EventType.forTransition(STARTING, RUNNING));
        assertEquals(EventType.RESTART_COMPLETED, EventType.forTransition(RESTARTING, RUNNING));
        assertEquals(EventType.HEALTH_RECOVERED, EventType.forTransition(UNHEALTHY, RUNNING));
        assertEquals(EventType.PROCESS_CRASHED, EventType.forTransition(RUNNING, FAILED));
        assertEquals(EventType.RESTART_REQUESTED, EventType.forTransition(FAILED, BACKOFF));
        assertEquals(EventType.CRASH_LOOP_ENTERED, EventType.forTransition(BACKOFF, CRASH_LOOP));
        for (LifecycleState s : LifecycleState.values()) {
            if (s != PENDING) {
                assertTrue(EventType.forTransition(PENDING, s).isLifecycle());
            }
        }
        assertFalse(EventType.WORKLOAD_CREATED.isLifecycle());
        assertFalse(EventType.CHAOS_INJECTED.isLifecycle());
    }

    @Test
    void notificationsOutOfOrderOrRepeatedStillGiveEachChangeOnceInTrueOrder() {
        EventPublisher publisher = new EventPublisher();
        InMemoryEventStore store = new InMemoryEventStore();
        publisher.subscribe(store);
        int[] n = {0};
        LifecycleEventBridge bridge = new LifecycleEventBridge(publisher, () -> "e" + (++n[0]), id -> null);

        ProcessInstance inst = new ProcessInstance("api-1", "api");
        StateChange starting = inst.transitionTo(STARTING, T0, "deploy");
        StateChange running = inst.transitionTo(RUNNING, T0.plusMillis(10), "started pid=1");
        StateChange failed = inst.transitionTo(FAILED, T0.plusSeconds(5), "exit code 3 after 5000ms");

        bridge.onStateChanged(inst, failed);                   // a fast exit can be reported first
        bridge.onStateChanged(inst, running);
        bridge.onStateChanged(inst, starting);
        bridge.onStateChanged(inst, failed);                   // and twice

        List<DomainEvent> events = store.events();
        assertEquals(List.of(EventType.PROCESS_STARTING, EventType.PROCESS_STARTED, EventType.PROCESS_CRASHED),
                events.stream().map(DomainEvent::type).toList());
        assertEquals(List.of("e1", "e2", "e3"), events.stream().map(DomainEvent::id).toList());
        DomainEvent crash = events.get(2);
        assertEquals("3", crash.data().get("exitCode"));
        assertEquals(Map.of("from", "RUNNING", "to", "FAILED", "reason", "exit code 3 after 5000ms", "exitCode", "3"),
                crash.data());
        assertEquals(T0.plusSeconds(5), crash.at());
        assertEquals("api", crash.workload());
        assertEquals("api-1", crash.instanceId());
    }

    @Test
    void aFailingListenerDoesNotStopTheOthers() {
        EventPublisher publisher = new EventPublisher();
        List<DomainEvent> got = new ArrayList<>();
        publisher.subscribe(e -> {
            throw new IllegalStateException("boom");
        });
        publisher.subscribe(got::add);
        publisher.publish(new DomainEvent("x", EventType.WORKLOAD_CREATED, T0, "api", null, null, Map.of()));
        assertEquals(1, got.size());
    }

    private static Simulation crashLoopSimulation() {
        Simulation sim = new Simulation(Simulation.Settings.defaults().withSeed(7));
        sim.deploy(WorkloadConfig.builder("svc").command("sim").desiredInstances(2)
                        .restartStrategy("backoff:initial=1s,max=8s,attempts=3").build(),
                SimulatedWorkload.service(Duration.ofSeconds(2), new FailureModel.CrashLoop(Duration.ofSeconds(3),
                        Duration.ofSeconds(25))));
        sim.deploy(WorkloadConfig.builder("web").command("sim").desiredInstances(1).build(),
                SimulatedWorkload.service(Duration.ofSeconds(1), FailureModel.none()));
        return sim;
    }

    @Test
    void stateRebuiltFromEventsMatchesTheLiveInstances() {
        try (Simulation sim = crashLoopSimulation()) {
            sim.runFor(Duration.ofMinutes(3));
            Map<String, StateProjection.InstanceState> projected = StateProjection.project(sim.events().events());
            List<InstanceView> live = sim.instances();
            assertEquals(live.size(), projected.size());
            for (InstanceView v : live) {
                StateProjection.InstanceState p = projected.get(v.instanceId());
                assertNotNull(p, v.instanceId());
                assertEquals(v.state(), p.state(), v.instanceId());
                assertEquals(v.runs(), p.runs(), v.instanceId() + " runs");
                assertEquals(v.restarts(), p.restarts(), v.instanceId() + " restarts");
            }
            assertTrue(projected.values().stream().anyMatch(p -> p.state() == CRASH_LOOP),
                    "the scenario includes a strategy that gave up");
            assertTrue(projected.get("svc-1").lastExitCode().isPresent());
        }
    }

    @Test
    void theSameSimulationGivesTheSameEvents() {
        List<DomainEvent> a;
        List<DomainEvent> b;
        try (Simulation sim = crashLoopSimulation()) {
            sim.runFor(Duration.ofMinutes(2));
            a = sim.events().events();
        }
        try (Simulation sim = crashLoopSimulation()) {
            sim.runFor(Duration.ofMinutes(2));
            b = sim.events().events();
        }
        assertTrue(a.size() > 20, "enough events to be meaningful: " + a.size());
        assertEquals(a, b, "ids, times, types and data are identical");
        assertEquals(EventType.WORKLOAD_CREATED, a.get(0).type());
        assertEquals("backoff:initial=1s,max=8s,attempts=3", a.get(0).data().get("strategy"));
        assertTrue(a.stream().filter(e -> e.type() == EventType.PROCESS_STARTED).allMatch(e -> e.data().containsKey("node")),
                "simulated RUNNING events name their node");
    }
}
