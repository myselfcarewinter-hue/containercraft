package com.containercraft.incident;

import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventType;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.Incident;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.*;

/** Phase 6: grouping failure events into incidents; every expected value worked out by hand. */
class IncidentManagerTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final List<DomainEvent> events = new ArrayList<>();
    private final IncidentManager manager = IncidentManager.withDefaults();

    private static Instant t(double seconds) {
        return T0.plusMillis(Math.round(seconds * 1000));
    }

    private void workload(String name, int desired, String strategy) {
        events.add(new DomainEvent("w" + events.size(), EventType.WORKLOAD_CREATED, T0, name, null, null,
                Map.of("instances", Integer.toString(desired), "strategy", strategy, "cpu", "500", "memory", "256")));
    }

    /** One lifecycle change; for RUNNING, {@code readyAfter} seconds of startup (readyAt data). */
    private void change(String inst, double at, LifecycleState from, LifecycleState to, String reason, double readyAfter) {
        Map<String, String> data = new HashMap<>(Map.of("from", from.name(), "to", to.name(), "reason", reason));
        if (to == RUNNING && from != UNHEALTHY) {
            data.put("readyAt", t(at + readyAfter).toString());
        }
        if (reason.contains("exit code ")) {
            data.put("exitCode", reason.replaceAll(".*exit code (-?\\d+).*", "$1"));
        }
        events.add(new DomainEvent("e" + events.size(), EventType.forTransition(from, to), t(at),
                inst.substring(0, inst.lastIndexOf('-')), inst, null, data));
    }

    private void change(String inst, double at, LifecycleState from, LifecycleState to, String reason) {
        change(inst, at, from, to, reason, 0);
    }

    private void start(String inst, double at) {
        change(inst, at, PENDING, STARTING, "deploy");
        change(inst, at, STARTING, RUNNING, "started", 0);
    }

    /** Crash, backoff {@code delay} s, restart that becomes ready after {@code startup} s. */
    private void crashAndRestart(String inst, double at, double delay, double startup) {
        change(inst, at, RUNNING, FAILED, "exit code 3 after 1000ms");
        change(inst, at, FAILED, BACKOFF, "backoff");
        change(inst, at + delay, BACKOFF, RESTARTING, "restart by backoff");
        change(inst, at + delay, RESTARTING, RUNNING, "restarted", startup);
    }

    @Test
    void aSingleCrashThatRecoversIsOneResolvedIncident() {
        workload("web", 1, "always:delay=1s");
        start("web-1", 0);
        crashAndRestart("web-1", 100, 1, 2);                   // down 100..103

        List<Incident> list = manager.incidents(events, t(200));
        assertEquals(1, list.size());
        Incident i = list.get(0);
        assertEquals("INC-001", i.id());
        assertEquals("web", i.workload());
        assertEquals(Incident.Status.RESOLVED, i.status());
        assertEquals(Incident.Kind.SINGLE_FAILURE, i.kind());
        assertEquals("crash (exit code 3)", i.cause());
        assertEquals("always:delay=1s", i.strategy());
        assertEquals(t(100), i.start());
        assertEquals(Optional.of(t(103)), i.end());
        assertEquals(Optional.of(Duration.ofSeconds(3)), i.recoveryDuration());
        assertEquals(Duration.ofSeconds(3), i.downtime());
        assertEquals(1, i.failures());
        assertEquals(1, i.restartAttempts());
        assertEquals(Set.of("web-1"), i.instances());
        assertEquals(Optional.of(Duration.ofSeconds(100)), i.failurePoints().get(0).upFor());
        assertEquals(Duration.ofSeconds(2), i.startupEstimate(), "median of launch-to-ready times 0 s and 2 s");
        assertEquals(1, i.failureEventIds().size());
        assertEquals(3, i.recoveryEventIds().size(), "restart requested, started, completed");
    }

    @Test
    void recoveredForLessThanTheStabilityWindowIsStillOpen() {
        workload("web", 1, "always");
        start("web-1", 0);
        crashAndRestart("web-1", 100, 1, 2);

        Incident i = manager.incidents(events, t(120)).get(0);  // up since 103, only 17 s
        assertEquals(Incident.Status.OPEN, i.status());
        assertEquals(Optional.empty(), i.end());
        assertEquals(Optional.empty(), i.recoveryDuration());
        assertEquals(t(120), i.observedUntil());
        assertEquals(Duration.ofSeconds(3), i.downtime());
        assertEquals(Incident.Status.RESOLVED, manager.incidents(events, t(133)).get(0).status(), "103 + 30 s");
    }

    @Test
    void aFailureWithinTheStabilityWindowJoinsTheIncidentAndALaterOneStartsANewIncident() {
        workload("web", 2, "backoff");
        start("web-1", 0);
        start("web-2", 0);
        crashAndRestart("web-1", 100, 1, 2);                   // up again at 103
        crashAndRestart("web-2", 110, 2, 2);                   // 7 s after: same incident; up at 114
        crashAndRestart("web-1", 200, 1, 2);                   // after 86 s stable: new incident

        List<Incident> list = manager.incidents(events, t(400));
        assertEquals(2, list.size());
        Incident a = list.get(0);
        assertEquals(Incident.Kind.REPEATED_FAILURE, a.kind());
        assertEquals(Set.of("web-1", "web-2"), a.instances());
        assertEquals(2, a.failures());
        assertEquals(2, a.restartAttempts());
        assertEquals(Optional.of(t(114)), a.end());
        assertEquals(Duration.ofSeconds(7), a.downtime(), "desired 2: down 100..103 and 110..114");
        assertEquals(Optional.of(Duration.ofSeconds(110)), a.failurePoints().get(1).upFor());
        Incident b = list.get(1);
        assertEquals("INC-002", b.id());
        assertEquals(Incident.Kind.SINGLE_FAILURE, b.kind());
        assertEquals(Optional.of(Duration.ofSeconds(97)), b.failurePoints().get(0).upFor(), "up since 103");
    }

    @Test
    void aStrategyThatGivesUpMakesAnOpenCrashLoopIncident() {
        workload("api", 1, "backoff:attempts=1");
        start("api-1", 0);
        crashAndRestart("api-1", 100, 1, 2);                   // ready at 103
        change("api-1", 104, RUNNING, FAILED, "exit code 3 after 3000ms");
        change("api-1", 104, FAILED, CRASH_LOOP, "backoff gave up");

        Incident i = manager.incidents(events, t(600)).get(0);
        assertEquals(Incident.Status.OPEN, i.status());
        assertEquals(Incident.Kind.CRASH_LOOP, i.kind());
        assertEquals(1, i.crashLoopEntries());
        assertEquals(2, i.failures());
        assertEquals(Duration.ofSeconds(499), i.downtime(), "100..600 minus the 1 s it was up");
        assertEquals(Optional.of(Duration.ofSeconds(1)), i.failurePoints().get(1).upFor());
        assertEquals(3, i.failureEventIds().size(), "two crashes plus the crash-loop entry");
    }

    @Test
    void aSupervisorKilledWithoutStopsDoesNotLeaveItsInstancesUpAfterTheRestore() {
        workload("api", 1, "always:delay=1s");
        start("api-1", 0);                                     // then the app is killed: no STOPPED event
        events.add(new DomainEvent("r", EventType.WORKLOAD_RESTORED, t(100), "api", null, null,
                Map.of("instances", "1", "strategy", "always:delay=1s")));
        start("api-2", 100);
        crashAndRestart("api-2", 110, 3, 0);                   // down 110..113

        List<Incident> list = manager.incidents(events, t(120));
        assertEquals(1, list.size());
        assertEquals(Duration.ofSeconds(3), list.get(0).downtime(), "api-1 must not count as up after 100");
        assertEquals(Incident.Status.OPEN, list.get(0).status());
        assertEquals(Incident.Status.RESOLVED, manager.incidents(events, t(143)).get(0).status(),
                "api-1 must not block recovery");
    }

    @Test
    void anIncidentStillOpenWhenTheSupervisorWasKilledEndsAtTheRestore() {
        workload("api", 1, "backoff:attempts=1");
        start("api-1", 0);
        change("api-1", 50, RUNNING, FAILED, "exit code 1 after 50000ms");
        change("api-1", 50, FAILED, CRASH_LOOP, "gave up");    // then killed, no stop recorded
        events.add(new DomainEvent("r", EventType.WORKLOAD_RESTORED, t(80), "api", null, null, Map.of()));

        Incident i = manager.incidents(events, t(500)).get(0);
        assertEquals(Incident.Status.ABANDONED, i.status());
        assertEquals(Optional.of(t(80)), i.end());
        assertEquals("stopped before recovery: supervisor restarted", i.endReason());
        assertEquals(Duration.ofSeconds(30), i.downtime());
    }

    @Test
    void aStopBeforeRecoveryAbandonsTheIncident() {
        workload("api", 1, "backoff");
        start("api-1", 0);
        change("api-1", 50, RUNNING, FAILED, "exit code 1 after 50000ms");
        change("api-1", 50, FAILED, CRASH_LOOP, "gave up");
        change("api-1", 80, CRASH_LOOP, STOPPED, "manual stop");      // no STOPPING step from CRASH_LOOP

        Incident i = manager.incidents(events, t(500)).get(0);
        assertEquals(Incident.Status.ABANDONED, i.status());
        assertEquals(Optional.of(t(80)), i.end());
        assertEquals("stopped before recovery: manual stop", i.endReason());
        assertEquals(Optional.empty(), i.recoveryDuration());
        assertEquals(Duration.ofSeconds(30), i.downtime());
    }

    @Test
    void aStopAfterEveryFailedInstanceCameBackCountsAsRecovered() {
        workload("web", 1, "always");
        start("web-1", 0);
        crashAndRestart("web-1", 100, 1, 2);
        change("web-1", 110, RUNNING, STOPPING, "shutdown");
        change("web-1", 110, STOPPING, STOPPED, "shutdown");

        Incident i = manager.incidents(events, t(110)).get(0);
        assertEquals(Incident.Status.RESOLVED, i.status());
        assertEquals(Optional.of(t(103)), i.end());
        assertTrue(i.endReason().contains("then stopped: shutdown"), i.endReason());
    }

    @Test
    void aFailedHealthCheckOpensAnIncidentAndTheFollowingKillIsNotCountedTwice() {
        workload("web", 1, "always");
        start("web-1", 0);
        change("web-1", 60, RUNNING, UNHEALTHY, "health check failed 3 times");
        change("web-1", 66, UNHEALTHY, FAILED, "killed: unhealthy, exit code 1 after 66000ms");
        change("web-1", 66, FAILED, BACKOFF, "always");
        change("web-1", 67, BACKOFF, RESTARTING, "restart");
        change("web-1", 67, RESTARTING, RUNNING, "restarted", 1);

        Incident i = manager.incidents(events, t(300)).get(0);
        assertEquals("health check", i.cause());
        assertEquals(1, i.failures());
        assertEquals(Incident.Kind.SINGLE_FAILURE, i.kind());
        assertEquals(Duration.ofSeconds(8), i.downtime(), "unhealthy from 60, ready again at 68");
        assertEquals(Optional.of(t(68)), i.end());
    }

    @Test
    void causesAreClassifiedFromTheFirstFailure() {
        assertEquals("chaos", cause("chaos: repeated-failure 1/4, exit code 137 after 1000ms"));
        assertEquals("oom (simulated)", cause("oom-killed (simulated): node-2 memory over capacity, exit code 137"));
        assertEquals("launch failure", cause("launch failed: no such program"));
        assertEquals("crash (exit code 3)", cause("exit code 3 after 10ms"));
    }

    private static String cause(String reason) {
        Map<String, String> data = new HashMap<>(Map.of("from", "RUNNING", "to", "FAILED", "reason", reason));
        if (reason.startsWith("exit code ")) {
            data.put("exitCode", "3");
        }
        return IncidentManager.cause(new DomainEvent("x", EventType.PROCESS_CRASHED, T0, "w", "w-1", null, data));
    }

    @Test
    void workloadsAreSeparateAndIdsFollowTheStartTime() {
        workload("a", 1, "always");
        workload("b", 1, "always");
        start("a-1", 0);
        start("b-1", 0);
        crashAndRestart("b-1", 10, 1, 0);
        crashAndRestart("a-1", 20, 1, 0);

        List<Incident> list = manager.incidents(events, t(100));
        assertEquals(List.of("INC-001", "INC-002"), list.stream().map(Incident::id).toList());
        assertEquals(List.of("b", "a"), list.stream().map(Incident::workload).toList());
        assertEquals(Optional.of(list.get(1)), manager.find(events, t(100), "inc-002"));
        List<DomainEvent> timeline = IncidentManager.timeline(events, list.get(0));
        assertTrue(timeline.stream().allMatch(e -> e.workload().equals("b")));
        assertEquals(4, timeline.size());
    }
}
