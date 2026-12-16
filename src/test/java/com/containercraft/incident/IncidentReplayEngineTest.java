package com.containercraft.incident;

import com.containercraft.chaos.ChaosInjector;
import com.containercraft.chaos.FailureScenario;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventType;
import com.containercraft.model.Incident;
import com.containercraft.simulation.FailureModel;
import com.containercraft.simulation.SimulatedWorkload;
import com.containercraft.simulation.Simulation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 6: replaying an incident's failure conditions under the recorded and other strategies.
 * The "recordings" are simulations, so the expected values can be worked out exactly.
 */
class IncidentReplayEngineTest {

    private final IncidentManager manager = IncidentManager.withDefaults();
    private final IncidentReplayEngine engine = new IncidentReplayEngine(manager, 42);

    private record Recording(List<DomainEvent> events, Instant end) {
        Incident incident(IncidentManager m) {
            List<Incident> list = m.incidents(events, end);
            assertEquals(1, list.size(), list.toString());
            return list.get(0);
        }
    }

    /**
     * A process that crashes 4 s after becoming ready, from 60 s until 100 s (then it is fixed),
     * under backoff 1, 2, 4, 8 s with a 2 s startup.
     */
    private static Recording crashingProcess(String strategy) {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults().withSeed(1))) {
            // The first run (ready at 2 s) lives until 60 s; later runs that are ready before 100 s fail
            // 4 s after becoming ready. Defined before deploy, which launches the first run.
            sim.runner().defineInstance("pay-1", SimulatedWorkload.service(Duration.ofSeconds(2),
                    new FailureModel.Replayed(Duration.ofSeconds(60), Duration.ofSeconds(4), Duration.ofSeconds(100))));
            sim.deploy(WorkloadConfig.builder("pay").command("sim").desiredInstances(1).restartStrategy(strategy).build(),
                    SimulatedWorkload.service(Duration.ofSeconds(2), FailureModel.none()));
            sim.runFor(Duration.ofMinutes(5));
            return new Recording(sim.events().events(), sim.clock().now());
        }
    }

    @Test
    void theFailureModelOfAProcessCrashIsExtractedFromItsTimings() {
        Recording rec = crashingProcess("backoff:initial=1s,max=30s,attempts=10");
        Incident inc = rec.incident(manager);
        // Failures: 60; restart 61 ready 63 fails 67; restart 69 ready 71 fails 75; restart 79 ready 81
        // fails 85; restart 93 ready 95 fails 99; restart 115 ready 117 >= 100: stays up.
        assertEquals(5, inc.failures());
        assertEquals(Incident.Status.RESOLVED, inc.status());
        assertEquals(Optional.of(Duration.ofSeconds(57)), inc.recoveryDuration(), "60 -> 117");
        assertEquals(Duration.ofSeconds(39), inc.failureSpan(), "60 -> 99");

        IncidentReplayEngine.ReplayModel m = engine.model(inc, null);
        assertFalse(m.externalKills());
        assertEquals(Duration.ofSeconds(2), m.startup());
        assertEquals(Map.of("pay-1", Duration.ofSeconds(12)), m.firstFailureAt(), "lead-in 2 s startup + 10 s");
        assertEquals(Duration.ofSeconds(4), m.uptime());
        assertEquals(Duration.ofSeconds(12 + 39), m.faultEnd());
        assertFalse(m.faultPersists());
        assertEquals(Duration.ofSeconds(12 + 39).plus(IncidentReplayEngine.AFTER_FAULT), m.duration());
    }

    @Test
    void replayWithTheRecordedStrategyReproducesTheRecording() {
        Recording rec = crashingProcess("backoff:initial=1s,max=30s,attempts=10");
        Incident inc = rec.incident(manager);
        IncidentReplayEngine.Report report = engine.compare(inc, new int[]{250, 128}, List.of(), null);

        IncidentReplayEngine.Result r = report.results().get(0);
        assertTrue(r.original());
        assertEquals(inc.failures(), r.failures());
        assertEquals(inc.restartAttempts(), r.restarts());
        assertEquals(inc.recoveryDuration(), r.recovery());
        assertEquals(inc.downtime(), r.downtime());
        assertEquals("the replay reproduces the recording within the tolerances",
                report.fidelity().get(report.fidelity().size() - 1), String.join("\n", report.fidelity()));
    }

    /**
     * Found by hand-testing the installed app: backoff gave up (crash loop), the user pressed Start,
     * and it crashed into a second crash loop. The replay used to stop after the first crash loop
     * (half the failures, "2 of 5 checks differ"); now it repeats the person's start.
     */
    @Test
    void aManualStartDuringTheIncidentIsRepeatedInTheReplay() {
        Recording rec;
        try (Simulation sim = new Simulation(Simulation.Settings.defaults().withSeed(1))) {
            sim.runner().defineInstance("pay-1", SimulatedWorkload.service(Duration.ofSeconds(2),
                    new FailureModel.Replayed(Duration.ofSeconds(60), Duration.ofSeconds(4), Duration.ofHours(10))));
            sim.deploy(WorkloadConfig.builder("pay").command("sim").desiredInstances(1)
                            .restartStrategy("backoff:initial=1s,max=30s,attempts=2").build(),
                    SimulatedWorkload.service(Duration.ofSeconds(2), FailureModel.none()));
            sim.runFor(Duration.ofSeconds(120));               // 60 fail, 2 restarts, crash loop at 75 s
            sim.start("pay");                                   // the person starts it again at 120 s
            sim.runFor(Duration.ofSeconds(60));                 // fails 126, 2 restarts, crash loop at 141 s
            rec = new Recording(sim.events().events(), sim.clock().now());
        }
        Incident inc = rec.incident(manager);
        assertEquals(6, inc.failures());
        assertEquals(4, inc.restartAttempts());
        assertEquals(2, inc.crashLoopEntries());
        assertEquals(List.of(Simulation.START.plusSeconds(120)), inc.manualStarts());

        IncidentReplayEngine.ReplayModel m = engine.model(inc, null);
        assertEquals(List.of(Duration.ofSeconds(12 + 60)), m.manualStarts(), "lead-in 12 s + 60 s after the first failure");
        assertTrue(m.describe().contains("started again by hand at"), m.describe());

        IncidentReplayEngine.Report report = engine.compare(inc, new int[]{250, 128}, List.of(), null);
        IncidentReplayEngine.Result r = report.results().get(0);
        assertEquals(6, r.failures());
        assertEquals(4, r.restarts());
        assertEquals(2, r.crashLoops());
        assertEquals("the replay reproduces the recording within the tolerances",
                report.fidelity().get(report.fidelity().size() - 1), String.join("\n", report.fidelity()));
    }

    @Test
    void otherStrategiesMakeTheirOwnDecisionsAgainstTheSameConditions() {
        Incident inc = crashingProcess("backoff:initial=1s,max=30s,attempts=10").incident(manager);
        IncidentReplayEngine.Report report = engine.compare(inc, new int[]{250, 128},
                List.of("always:delay=1s", "backoff:initial=1s,max=30s,attempts=2"), null);
        assertEquals(3, report.results().size());

        // always:delay=1s, replay times (lead-in 12 s, fault until 51 s): fails at 12, 19, 26, 33, 40, 47;
        // restart at 48 ready 50 < 51 fails 54; restart 55 ready 57 >= 51: up. 7 failures, recovery 45 s.
        IncidentReplayEngine.Result always = report.results().get(1);
        assertEquals(7, always.failures());
        assertEquals(7, always.restarts());
        assertEquals(Optional.of(Duration.ofSeconds(45)), always.recovery());
        // Its restarts happen 1 s after each failure: its own decisions, not the recorded 1, 2, 4, 8 s.
        List<DomainEvent> crashes = always.events().stream().filter(e -> e.type() == EventType.PROCESS_CRASHED).toList();
        List<DomainEvent> restarts = always.events().stream().filter(e -> e.type() == EventType.RESTART_STARTED).toList();
        for (int k = 0; k < restarts.size(); k++) {
            assertEquals(crashes.get(k).at().plusSeconds(1), restarts.get(k).at());
        }

        // backoff with 2 attempts gives up after the third failure and never recovers.
        IncidentReplayEngine.Result giveUp = report.results().get(2);
        assertEquals(1, giveUp.crashLoops());
        assertEquals("OPEN", giveUp.status());
        assertEquals(Optional.empty(), giveUp.recovery());
        String text = report.format();
        assertTrue(text.contains("recorded: backoff") && text.contains("always:delay=1s"), text);
        assertTrue(text.contains("simulated replay"), "the report says it is simulated");
    }

    @Test
    void chaosKillsAreReplayedAsExternalKillsAtTheRecordedTimes() {
        List<DomainEvent> events;
        Instant end;
        try (Simulation sim = new Simulation(Simulation.Settings.defaults().withSeed(3))) {
            sim.deploy(WorkloadConfig.builder("svc").command("sim").desiredInstances(2).restartStrategy("backoff").build(),
                    SimulatedWorkload.service(Duration.ofSeconds(2), FailureModel.none()));
            ChaosInjector chaos = new ChaosInjector(sim, 3);
            chaos.schedule(FailureScenario.parse("repeated-failure:target=svc-1,times=4,every=5s,at=1m"));
            sim.runFor(Duration.ofMinutes(5));
            events = sim.events().events();
            end = sim.clock().now();
        }
        Incident inc = new Recording(events, end).incident(manager);
        assertEquals("chaos", inc.cause());
        IncidentReplayEngine.ReplayModel m = engine.model(inc, null);
        assertTrue(m.externalKills());
        assertEquals(4, m.kills().size());
        assertEquals(Duration.ofSeconds(12), m.kills().get(0).at());

        IncidentReplayEngine.Report report = engine.compare(inc, new int[]{250, 128}, List.of("always:delay=1s"), null);
        IncidentReplayEngine.Result same = report.results().get(0);
        assertEquals(inc.failures(), same.failures());
        assertEquals(inc.recoveryDuration(), same.recovery());
        assertEquals(inc.downtime(), same.downtime());
        assertTrue(same.events().stream().anyMatch(e -> e.get("reason").orElse("").startsWith("chaos: replayed kill 1/4")));
        assertTrue(same.events().stream().allMatch(e -> ("replay-" + inc.id()).equals(e.experiment())),
                "replay events carry the replay experiment id");
    }

    @Test
    void anIncidentThatNeverRecoveredIsReplayedWithAFaultThatPersists() {
        Incident inc = crashingProcess("backoff:initial=1s,max=30s,attempts=2").incident(manager);
        assertEquals(Incident.Status.OPEN, inc.status());
        assertEquals(Incident.Kind.CRASH_LOOP, inc.kind());
        IncidentReplayEngine.ReplayModel m = engine.model(inc, Duration.ofMinutes(4));
        assertTrue(m.faultPersists());
        assertEquals(Duration.ofMinutes(4), m.faultEnd());
        IncidentReplayEngine.Report report = engine.compare(inc, new int[]{250, 128}, List.of("always:delay=1s"), null);
        assertEquals(Duration.ofSeconds(12 + 240), report.model().duration(),
                "same window as the recording: observed from 60 s to the end at 300 s");
        assertEquals(Duration.ofSeconds(232), inc.downtime(), "240 s observed minus the up periods 63-67 and 71-75");
        assertEquals("OPEN", report.results().get(0).status());
        assertEquals(inc.downtime(), report.results().get(0).downtime());
        assertTrue(report.fidelity().get(report.fidelity().size() - 1).contains("reproduces"),
                String.join("\n", report.fidelity()));
        assertEquals(Optional.empty(), report.results().get(1).recovery(), "nothing recovers from a permanent fault");
    }

    @Test
    void recordedInstanceIdsAreMappedOntoTheSimulatedSlots() {
        assertEquals(Map.of("w-2", "w-2", "w-7", "w-1"),
                IncidentReplayEngine.mapInstances("w", 2, List.of("w-7", "w-2")));
        assertEquals(Map.of("w-5", "w-1"), IncidentReplayEngine.mapInstances("w", 1, List.of("w-5", "w-6")),
                "instances beyond the desired count are left out");
    }

    @Test
    void anUnknownAlternativeStrategyIsRejected() {
        Incident inc = crashingProcess("always:delay=1s").incident(manager);
        assertThrows(IllegalArgumentException.class,
                () -> engine.compare(inc, new int[]{250, 128}, List.of("sometimes"), null));
    }
}
