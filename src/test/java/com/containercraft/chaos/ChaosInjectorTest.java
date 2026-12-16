package com.containercraft.chaos;

import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.evaluation.NodeMetrics;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.model.InstanceView;
import com.containercraft.model.WorkerNode;
import com.containercraft.simulation.FailureModel;
import com.containercraft.simulation.SimulatedWorkload;
import com.containercraft.simulation.Simulation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.*;

class ChaosInjectorTest {

    private static WorkloadConfig cfg(String name, int instances, String strategy, int cpu, int mem) {
        return WorkloadConfig.builder(name).command("simulated").desiredInstances(instances)
                .resources(new ResourceConfig(cpu, mem)).restartStrategy(strategy).build();
    }

    private static Simulation simWith(WorkerNode... nodes) {
        Simulation.Settings s = Simulation.Settings.defaults();
        return new Simulation(nodes.length == 0 ? s : s.withNodes(List.of(nodes)));
    }

    private static InstanceView view(Simulation sim, String id) {
        return sim.instances().stream().filter(v -> v.instanceId().equals(id)).findFirst().orElseThrow();
    }

    private static long killed(ChaosInjector c) {
        return c.injections().stream().filter(i -> i.detail().startsWith("killed")).count();
    }

    @Test
    void processCrashKillsTheLowestRunningInstanceAndTheStrategyRestartsIt() {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 2, "always:delay=1s", 250, 256), SimulatedWorkload.STABLE);
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            chaos.schedule(FailureScenario.parse("crash:target=api,at=30s"));
            sim.runFor(Duration.ofSeconds(32));

            assertEquals(List.of(new ChaosInjection(Duration.ofSeconds(30), "crash", "api-1", "killed")),
                    chaos.injections());
            assertTrue(sim.timeline().stream().anyMatch(e -> e.to() == FAILED
                    && e.reason().startsWith("chaos: crash, exit code 137")), "reason shows the chaos cause");
            assertEquals(RUNNING, view(sim, "api-1").state());
            assertEquals(1, view(sim, "api-1").restarts());
            assertEquals(0, view(sim, "api-2").restarts());
        }
    }

    @Test
    void crashWithNothingRunningIsRecordedAsNothingDone() {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 1, "always", 250, 256), SimulatedWorkload.STABLE);
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            chaos.schedule(new FailureScenario.ProcessCrash("api", Duration.ofSeconds(20)));
            sim.runFor(Duration.ofSeconds(10));
            sim.stop("api");
            sim.runFor(Duration.ofSeconds(20));
            assertEquals("no running instance, nothing done", chaos.injections().get(0).detail());
            assertEquals(STOPPED, view(sim, "api-1").state(), "chaos never restarts a stopped workload");
        }
    }

    @Test
    void unknownTargetsAreRejectedWhenScheduling() {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 1, "always", 250, 256), SimulatedWorkload.STABLE);
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            assertThrows(IllegalArgumentException.class, () -> chaos.schedule(FailureScenario.parse("crash:target=nope,at=1s")));
            assertThrows(IllegalArgumentException.class,
                    () -> chaos.schedule(FailureScenario.parse("node-overload:node=node-9,cpu=1,at=1s,for=1s")));
            assertThrows(IllegalArgumentException.class, () -> chaos.schedule(
                    FailureScenario.parse("startup-delay:target=api-1,extra=1s,from=0s,until=5s")),
                    "startup-delay needs a workload, not an instance");
        }
    }

    @Test
    void randomCrashWithProbabilityOneHitsEveryRunningInstanceAtEveryTick() {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 2, "always:delay=1s", 250, 256), SimulatedWorkload.STABLE);
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            chaos.schedule(FailureScenario.parse("random-crash:p=1,every=10s,until=35s"));
            sim.runFor(Duration.ofMinutes(2));
            assertEquals(8, killed(chaos), "ticks at 0, 10, 20, 30 s; two instances each");
            assertEquals(Duration.ofSeconds(30), chaos.injections().get(7).at());
        }
    }

    @Test
    void randomCrashIsRepeatableForTheSameSeedAndDiffersForAnother() {
        assertEquals(randomRun(7), randomRun(7));
        assertNotEquals(randomRun(7), randomRun(8));
    }

    private static List<ChaosInjection> randomRun(long chaosSeed) {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 3, "backoff", 250, 256), SimulatedWorkload.service(Duration.ofSeconds(1), FailureModel.none()));
            ChaosInjector chaos = new ChaosInjector(sim, chaosSeed);
            chaos.schedule(FailureScenario.parse("random-crash:target=api,p=0.05,every=1s"));
            sim.runFor(Duration.ofMinutes(10));
            assertTrue(killed(chaos) > 5, "the scenario should cause several crashes");
            return List.copyOf(chaos.injections());
        }
    }

    @Test
    void startupDelayOnlyAffectsRunsStartedInsideTheWindow() {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 1, "always:delay=1s", 250, 256),
                    SimulatedWorkload.service(Duration.ofSeconds(2), FailureModel.none()));
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            chaos.schedule(FailureScenario.parse("startup-delay:target=api,extra=20s,from=60s,until=120s"));
            chaos.schedule(FailureScenario.parse("crash:target=api-1,at=70s"));
            chaos.schedule(FailureScenario.parse("crash:target=api-1,at=150s"));

            sim.runFor(Duration.ofSeconds(80));
            assertEquals(Simulation.START.plusSeconds(71 + 2 + 20),
                    sim.runner().handle("api-1").orElseThrow().readyAt(), "restart at 71 s inside the window");
            sim.runFor(Duration.ofSeconds(80));
            assertEquals(Simulation.START.plusSeconds(151 + 2),
                    sim.runner().handle("api-1").orElseThrow().readyAt(), "window over: normal startup again");
            WorkloadMetrics m = sim.workloadMetrics().get(0);
            // down: 0-2 (first start), 70-93 (crash + delayed start), 150-153 -> 2 + 23 + 3 = 28 s
            assertEquals(Duration.ofSeconds(28), m.downtime());
        }
    }

    @Test
    void resourceSpikeOverMemoryCausesASimulatedOomKillAndEndsOnTime() {
        try (Simulation sim = simWith(new WorkerNode("only", 1000, 1000))) {
            sim.deploy(cfg("api", 2, "always:delay=1s", 250, 400), SimulatedWorkload.STABLE);
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            chaos.schedule(FailureScenario.parse("resource-spike:target=api,mem=2,at=10s,for=30s"));
            sim.runFor(Duration.ofSeconds(11));

            // 400 + 400 MB requested, +400 each -> 1600 > 1000: the newest placement (api-2) is ended.
            assertTrue(chaos.injections().stream().anyMatch(i -> i.target().equals("api-2") && i.detail().startsWith("oom")),
                    chaos.injections().toString());
            assertEquals(RUNNING, view(sim, "api-1").state());
            WorkerNode node = sim.cluster().nodes().get(0);
            assertEquals(800, node.usedMemory(), "api-1 still uses request + spike");
            assertTrue(sim.timeline().stream().anyMatch(e -> e.reason().startsWith("oom-killed (simulated)")));

            sim.runFor(Duration.ofSeconds(40));                // spike ends at 40 s; api-2 then fits again
            assertEquals(RUNNING, view(sim, "api-2").state());
            assertEquals(800, node.usedMemory(), "two plain requests of 400 MB");
            assertTrue(sim.cluster().rejections() > 0, "api-2 could not be placed during the spike");
        }
    }

    @Test
    void nodeOverloadKillsNewestInstancesForMemoryAndBlocksPlacementForCpu() {
        try (Simulation sim = simWith(new WorkerNode("only", 2000, 2000))) {
            sim.deploy(cfg("api", 3, "always:delay=1s", 250, 500), SimulatedWorkload.STABLE);
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            chaos.schedule(FailureScenario.parse("node-overload:node=only,cpu=2000,mem=1200,at=10s,for=20s"));
            sim.runFor(Duration.ofSeconds(20));

            // memory 1500 + 1200 = 2700 > 2000: api-3 (newest) then api-2 are ended.
            List<String> oom = chaos.injections().stream().filter(i -> i.detail().startsWith("oom"))
                    .map(ChaosInjection::target).toList();
            assertEquals(List.of("api-3", "api-2"), oom);
            assertTrue(sim.cluster().nodes().get(0).isOverloaded(), "CPU 2750 of 2000");
            assertNotEquals(RUNNING, view(sim, "api-3").state(), "cannot be placed while overloaded");

            sim.runFor(Duration.ofSeconds(40));
            sim.instances().forEach(v -> assertEquals(RUNNING, v.state(), v.instanceId()));
            NodeMetrics nm = sim.metrics().nodes().get(0);
            assertTrue(nm.overloadedFraction() > 0.25 && nm.overloadedFraction() < 0.40,
                    "overloaded for about 20 of 60 s, was " + nm.overloadedFraction());
            assertTrue(nm.peakLoad() > 1.0);
        }
    }

    @Test
    void repeatedFailureDrivesBackoffIntoCrashLoop() {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 1, "backoff:initial=1s,attempts=2", 250, 256), SimulatedWorkload.STABLE);
            ChaosInjector chaos = new ChaosInjector(sim, 1);
            chaos.schedule(FailureScenario.parse("repeated-failure:target=api-1,times=3,every=10s,at=30s"));
            sim.runFor(Duration.ofMinutes(2));

            // 30 s: up 30 s (stable, counter resets) -> attempt 1; 40 s -> attempt 2; 50 s -> gives up.
            assertEquals(3, killed(chaos));
            assertEquals(List.of(Duration.ofSeconds(30), Duration.ofSeconds(40), Duration.ofSeconds(50)),
                    chaos.injections().stream().map(ChaosInjection::at).toList());
            assertEquals(CRASH_LOOP, view(sim, "api-1").state());
            WorkloadMetrics m = sim.workloadMetrics().get(0);
            assertEquals(1, m.crashLoopEntries());
            assertEquals(2, m.restarts());
            assertEquals(2, m.wastedRestarts());
        }
    }

    @Test
    void experimentRunsEveryScenarioAndIsRepeatable() {
        ChaosExperiment exp = new ChaosExperiment("e1", 3, Duration.ofMinutes(5), List.of(
                FailureScenario.parse("crash:target=api,at=20s"),
                FailureScenario.parse("random-crash:target=api,p=0.02,every=2s"),
                FailureScenario.parse("repeated-failure:target=api-2,times=2,every=15s,at=60s")));
        assertEquals(runExperiment(exp), runExperiment(exp));
    }

    private static List<ChaosInjection> runExperiment(ChaosExperiment exp) {
        try (Simulation sim = simWith()) {
            sim.deploy(cfg("api", 3, "circuit-breaker", 250, 256), SimulatedWorkload.service(Duration.ofSeconds(1), FailureModel.none()));
            ChaosInjector chaos = new ChaosInjector(sim, exp.seed());
            chaos.scheduleAll(exp);
            sim.runFor(exp.duration());
            return List.copyOf(chaos.injections());
        }
    }

    @Test
    void scenarioTextFormsParseAndMistakesAreExplained() {
        assertEquals(new FailureScenario.ProcessCrash("a-1", Duration.ofSeconds(30)), FailureScenario.parse("crash:target=a-1,at=30s"));
        assertEquals(new FailureScenario.RandomCrash(Optional.empty(), 0.1, Duration.ofSeconds(10), Duration.ZERO, Optional.empty()),
                FailureScenario.parse("random-crash:p=0.1,every=10s"));
        assertEquals(new FailureScenario.StartupDelay("a", Duration.ofSeconds(20), Duration.ofMinutes(1), Duration.ofMinutes(3)),
                FailureScenario.parse("startup-delay:target=a,extra=20s,from=1m,until=3m"));
        assertEquals(new FailureScenario.ResourceSpike("a", 2, 1, Duration.ofMinutes(1), Duration.ofMinutes(2)),
                FailureScenario.parse("resource-spike:target=a,cpu=2,at=1m,for=2m"));
        assertEquals(new FailureScenario.NodeOverload("node-1", 0, 6000, Duration.ofMinutes(1), Duration.ofMinutes(2)),
                FailureScenario.parse("node-overload:node=node-1,mem=6000,at=1m,for=2m"));
        assertEquals(new FailureScenario.RepeatedFailure("a-1", 5, Duration.ofSeconds(10), Duration.ofSeconds(30)),
                FailureScenario.parse("repeated-failure:target=a-1,times=5,every=10s,at=30s"));

        assertMessage("crash:target=a", "needs at=");
        assertMessage("crash:target=a,at=1s,p=1", "unknown parameter 'p'");
        assertMessage("random-crash:p=2,every=1s", "p must be > 0 and <= 1");
        assertMessage("resource-spike:target=a,at=1s,for=1s", "one of them > 1");
        assertMessage("explode:target=a", "unknown scenario 'explode'");
        assertMessage("startup-delay:target=a,extra=1s,from=5s,until=2s", "until must be after from");
    }

    private static void assertMessage(String spec, String expected) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> FailureScenario.parse(spec));
        assertTrue(e.getMessage().contains(expected), spec + " -> " + e.getMessage());
    }
}
