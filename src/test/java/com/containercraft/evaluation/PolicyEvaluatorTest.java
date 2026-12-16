package com.containercraft.evaluation;

import com.containercraft.chaos.ChaosScenario;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.events.DomainEvent;
import com.containercraft.incident.IncidentManager;
import com.containercraft.incident.IncidentReplayEngine;
import com.containercraft.incident.IncidentScenario;
import com.containercraft.model.Incident;
import com.containercraft.simulation.FailureModel;
import com.containercraft.simulation.SimulatedWorkload;
import com.containercraft.simulation.Simulation;
import com.containercraft.simulation.SimulationSetup;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 7: the evaluator runs every strategy under the same conditions; scenario values by hand. */
class PolicyEvaluatorTest {

    private static final Instant NOW = Instant.parse("2026-12-10T08:00:00Z");

    /** Records every call; the result depends only on the seed. */
    private static final class Recording implements EvaluationScenario {
        final List<String> calls = new ArrayList<>();
        final boolean deterministic;

        Recording(boolean deterministic) {
            this.deterministic = deterministic;
        }

        public String kind() { return "chaos"; }
        public String describe() { return "fake"; }
        public Map<String, String> configuration() { return Map.of("k", "v"); }
        public boolean deterministic() { return deterministic; }

        public RunMetrics run(String strategy, long seed) {
            calls.add(strategy + "@" + seed);
            return new RunMetrics(seed, Duration.ofMinutes(1), Duration.ofSeconds(seed), 1, 1, 0, 0,
                    List.of(Duration.ofSeconds(2)), 1, 0, 0);
        }
    }

    @Test
    void everyStrategyGetsTheSameSeeds() {
        Recording s = new Recording(false);
        ComparisonReport r = new PolicyEvaluator().evaluate(s, List.of("always", "backoff", "always"), 3, 10, "r1", NOW);
        assertEquals(List.of("always@10", "always@11", "always@12", "backoff@10", "backoff@11", "backoff@12"), s.calls,
                "duplicates dropped, same seeds for each strategy");
        assertEquals(List.of(10L, 11L, 12L), r.seeds());
        assertEquals(Duration.ofSeconds(11), r.results().get(0).meanDowntime());
        assertEquals(Map.of("k", "v"), r.configuration());
        assertTrue(r.notes().isEmpty());
        assertEquals("r1", r.id());
        assertEquals(NOW, r.createdAt());
    }

    @Test
    void aDeterministicScenarioRunsOnceAndSaysSo() {
        Recording s = new Recording(true);
        ComparisonReport r = new PolicyEvaluator().evaluate(s, List.of("always"), 5, 1, "r2", NOW);
        assertEquals(List.of("always@1"), s.calls);
        assertTrue(r.notes().get(0).contains("5 runs would give identical results"), r.notes().toString());
        ComparisonReport single = new PolicyEvaluator().evaluate(new Recording(false), List.of("always"), 1, 1, "r3", NOW);
        assertTrue(single.notes().get(0).contains("one run per strategy"), single.notes().toString());
    }

    @Test
    void badInputIsRejected() {
        PolicyEvaluator e = new PolicyEvaluator();
        assertThrows(IllegalArgumentException.class, () -> e.evaluate(new Recording(false), List.of("sometimes"), 1, 1, "x", NOW));
        assertThrows(IllegalArgumentException.class, () -> e.evaluate(new Recording(false), List.of(), 1, 1, "x", NOW));
        assertThrows(IllegalArgumentException.class, () -> e.evaluate(new Recording(false), List.of("always"), 0, 1, "x", NOW));
    }

    @Test
    void aChaosScenarioRunMatchesTheHandComputedResult() {
        // 1 workload x 1 instance, startup 2 s, always:delay=1s; killed at 30, 40, 50 s (it is running each
        // time: restart 1 s + startup 2 s). Downtime: first startup 0-2 + 3 x 3 s = 11 s. Restarts at 31 and
        // 41 fail again within 30 s: 2 wasted. One episode: 30 s -> ready 53 s, recovery 23 s.
        SimulationSetup setup = new SimulationSetup(5, 2, 0, 0, "least-loaded", 1, 1, "none", Duration.ofSeconds(2));
        ChaosScenario s = new ChaosScenario(setup, Duration.ofMinutes(3),
                List.of("repeated-failure:target=svc-1-1,times=3,every=10s,at=30s"), 5);
        RunMetrics m = s.run("always:delay=1s", 5);
        assertEquals(Duration.ofSeconds(11), m.downtime());
        assertEquals(3, m.failures());
        assertEquals(3, m.restarts());
        assertEquals(2, m.wastedRestarts());
        assertEquals(List.of(Duration.ofSeconds(23)), m.recoveries());
        assertEquals(1, m.recoveredInWindow());
        assertEquals(3, m.injected());
        assertEquals(Duration.ofMinutes(3), m.observed());
        assertEquals(m, s.run("always:delay=1s", 5), "same strategy and seed: same result");
        assertEquals("chaos", s.kind());
        assertTrue(s.configuration().containsKey("first chaos seed"));
    }

    @Test
    void anIncidentScenarioUsesTheReplayedIncidentsNumbers() {
        // Recording (as in IncidentReplayEngineTest): crashes 4 s after ready from 60 s to 100 s, backoff 1,2,4,8,16 s,
        // startup 2 s: 5 failures, recovery 57 s.
        List<DomainEvent> events;
        Instant end;
        String strategy = "backoff:initial=1s,max=30s,attempts=10";
        try (Simulation sim = new Simulation(Simulation.Settings.defaults().withSeed(1))) {
            sim.runner().defineInstance("pay-1", SimulatedWorkload.service(Duration.ofSeconds(2),
                    new FailureModel.Replayed(Duration.ofSeconds(60), Duration.ofSeconds(4), Duration.ofSeconds(100))));
            sim.deploy(WorkloadConfig.builder("pay").command("sim").restartStrategy(strategy).build(),
                    SimulatedWorkload.service(Duration.ofSeconds(2), FailureModel.none()));
            sim.runFor(Duration.ofMinutes(5));
            events = sim.events().events();
            end = sim.clock().now();
        }
        Incident inc = IncidentManager.withDefaults().incidents(events, end).get(0);
        IncidentScenario s = new IncidentScenario(new IncidentReplayEngine(IncidentManager.withDefaults(), 42), inc,
                new int[]{250, 128}, null);
        assertTrue(s.deterministic());
        RunMetrics m = s.run(strategy, 99);
        assertEquals(5, m.failures());
        assertEquals(inc.downtime(), m.downtime());
        assertEquals(List.of(Duration.ofSeconds(57)), m.recoveries());
        assertEquals(1, m.recoveredInWindow());
        assertEquals(0, m.unrecovered());
        assertEquals(Duration.ofSeconds(57), m.observed(), "from the first failure until recovered");

        ComparisonReport r = new PolicyEvaluator().evaluate(s, List.of(strategy, "always:delay=1s"), 3, 42, "inc", NOW);
        assertEquals(1, r.seeds().size());
        // always:delay=1s against the same model: 7 failures, recovery 45 s (IncidentReplayEngineTest).
        assertEquals(List.of(Duration.ofSeconds(45)), r.result("always:delay=1s").orElseThrow().recoveries());
        assertTrue(r.configuration().get("recorded").startsWith("failures 5, restarts 5"), r.configuration().toString());
    }
}
