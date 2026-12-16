package com.containercraft.simulation;

import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import com.containercraft.model.WorkerNode;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The real Phase 2-3 recovery code (ProcessManager, RecoveryManager, ReconciliationEngine) running
 * on virtual time with the SimulatedRunner.
 */
class SimulationTest {

    private static WorkloadConfig cfg(String name, int instances, String strategy) {
        return WorkloadConfig.builder(name).command("simulated").desiredInstances(instances)
                .resources(new ResourceConfig(250, 256)).restartStrategy(strategy).build();
    }

    private static List<LifecycleState> statesOf(Simulation sim, String instanceId) {
        return sim.timeline().stream().filter(e -> e.instanceId().equals(instanceId))
                .map(Simulation.TimelineEntry::to).toList();
    }

    @Test
    void crashIsRestartedAfterTheStrategyDelayOnVirtualTime() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("api", 1, "always:delay=2s"), SimulatedWorkload.service(Duration.ofSeconds(1),
                    new FailureModel.CrashLoop(Duration.ofSeconds(4), Duration.ofSeconds(20))));
            sim.runFor(Duration.ofSeconds(4));
            assertEquals(RUNNING, sim.instances().get(0).state());
            sim.runFor(Duration.ofSeconds(1));                         // crash at 1 s startup + 4 s
            assertEquals(BACKOFF, sim.instances().get(0).state());
            sim.runFor(Duration.ofSeconds(2));                         // restart after 2 s
            InstanceView v = sim.instances().get(0);
            assertEquals(RUNNING, v.state());
            assertEquals(1, v.restarts());

            sim.runFor(Duration.ofMinutes(5));                         // the fault ends at 20 s
            v = sim.instances().get(0);
            assertEquals(RUNNING, v.state());
            assertEquals(3, v.restarts(), "runs ready at 1s, 8s, 15s crash; the run ready at 22s survives");
            assertEquals(List.of(STARTING, RUNNING, FAILED, BACKOFF, RESTARTING, RUNNING),
                    statesOf(sim, "api-1").subList(0, 6));
        }
    }

    @Test
    void backoffGivesUpAndReconciliationDoesNotCreateAReplacement() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("bad", 2, "backoff:initial=1s,attempts=2"), SimulatedWorkload.service(Duration.ZERO,
                    new FailureModel.CrashLoop(Duration.ofSeconds(1), Duration.ofHours(1))));
            sim.runFor(Duration.ofMinutes(2));
            List<InstanceView> views = sim.instances();
            assertEquals(2, views.size(), "no extra instances were created");
            views.forEach(v -> {
                assertEquals(CRASH_LOOP, v.state());
                assertEquals(2, v.restarts());
            });
            assertEquals(2, sim.transitionsInto(CRASH_LOOP));
            assertEquals(6, sim.transitionsInto(FAILED));
        }
    }

    @Test
    void manualStopInSimulationIsNeverRestarted() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("api", 2, "always:delay=1s"), SimulatedWorkload.service(Duration.ZERO,
                    new FailureModel.RandomFailure(Duration.ofSeconds(10))));
            sim.runFor(Duration.ofSeconds(30));
            sim.stop("api");
            long restartsBefore = sim.transitionsInto(RESTARTING);
            sim.runFor(Duration.ofMinutes(10));
            sim.instances().forEach(v -> assertEquals(STOPPED, v.state()));
            assertEquals(restartsBefore, sim.transitionsInto(RESTARTING));
            assertEquals(0, sim.runner().liveCount());
            assertEquals(0, sim.cluster().nodes().stream().mapToInt(WorkerNode::instanceCount).sum());
        }
    }

    @Test
    void sameSeedGivesTheSameTimelineDifferentSeedDoesNot() {
        List<Simulation.TimelineEntry> a = runRandom(42);
        List<Simulation.TimelineEntry> b = runRandom(42);
        List<Simulation.TimelineEntry> c = runRandom(43);
        assertTrue(a.size() > 20, "the scenario should produce many changes, got " + a.size());
        assertEquals(a, b);
        assertNotEquals(a, c);
    }

    private static List<Simulation.TimelineEntry> runRandom(long seed) {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults().withSeed(seed))) {
            sim.deploy(cfg("api", 3, "backoff:initial=1s,attempts=10"), SimulatedWorkload.service(Duration.ofSeconds(1),
                    new FailureModel.RandomFailure(Duration.ofSeconds(30))));
            sim.deploy(cfg("worker", 2, "always:delay=2s"), SimulatedWorkload.service(Duration.ofSeconds(2),
                    new FailureModel.RandomFailure(Duration.ofMinutes(1))));
            sim.runFor(Duration.ofMinutes(10));
            return List.copyOf(sim.timeline());
        }
    }

    @Test
    void instanceThatDoesNotFitFailsToLaunchAndIsPlacedOnceRoomFreesUp() {
        Simulation.Settings s = Simulation.Settings.defaults()
                .withNodes(List.of(new WorkerNode("only", 1000, 1024)));
        try (Simulation sim = new Simulation(s)) {
            WorkloadConfig big = WorkloadConfig.builder("big").command("simulated").desiredInstances(2)
                    .resources(new ResourceConfig(600, 256)).restartStrategy("always:delay=5s").build();
            // big-1 is a job that finishes after 20 s; big-2 cannot fit until then.
            sim.deploy(big, SimulatedWorkload.job(Duration.ZERO, Duration.ofSeconds(20), FailureModel.none()));
            assertEquals(FAILED, sim.instances().get(1).state());
            assertTrue(sim.cluster().rejections() >= 1);
            sim.runFor(Duration.ofSeconds(22));
            // big-1 finished at 20 s and freed the node; big-2's retry (every 5 s) then found room.
            assertEquals(RUNNING, sim.instances().get(1).state());
            assertTrue(sim.timeline().stream().anyMatch(e -> e.reason().contains("no node can fit big-2")));
        }
    }

    @Test
    void schedulerChoiceChangesWherePlacementsGo() {
        Simulation.Settings base = Simulation.Settings.defaults().withNodes(Simulation.defaultNodes(3));
        try (Simulation rr = new Simulation(base.withScheduler("round-robin"));
             Simulation bp = new Simulation(base.withScheduler("bin-packing"))) {
            rr.deploy(cfg("api", 3, "always"), SimulatedWorkload.STABLE);
            bp.deploy(cfg("api", 3, "always"), SimulatedWorkload.STABLE);
            assertEquals(List.of(1, 1, 1), rr.cluster().nodes().stream().map(WorkerNode::instanceCount).toList());
            assertEquals(3, bp.cluster().nodes().stream().mapToInt(WorkerNode::instanceCount).max().orElse(0),
                    "bin packing puts all three on one node");
        }
    }

    @Test
    void tenThousandVirtualInstancesRunWithoutAThreadEach() {
        int threadsBefore = Thread.activeCount();
        Simulation.Settings s = Simulation.Settings.defaults().withTimelineLimit(0)
                .withNodes(List.of(new WorkerNode("huge-1", 5_000_000, 5_000_000),
                        new WorkerNode("huge-2", 5_000_000, 5_000_000)));
        long t0 = System.nanoTime();
        try (Simulation sim = new Simulation(s)) {
            for (int w = 1; w <= 100; w++) {
                sim.deploy(cfg("w" + w, 100, "backoff:initial=1s,attempts=20"),
                        SimulatedWorkload.service(Duration.ofSeconds(1), new FailureModel.RandomFailure(Duration.ofMinutes(5))));
            }
            sim.runFor(Duration.ofMinutes(10));
            SimulationSummary sum = sim.summary();
            assertEquals(10_000, sum.instances());
            assertTrue(sum.failures() > 10_000, "about 2 failures per instance expected, got " + sum.failures());
            assertTrue(sum.droppedTimelineEntries() > 0);
            assertTrue(Thread.activeCount() <= threadsBefore + 2, "no thread per workload");
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 60_000, "took " + ms + " ms");
    }

    @Test
    void summaryCountsAreConsistent() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("api", 3, "always:delay=1s"), SimulatedWorkload.service(Duration.ZERO,
                    new FailureModel.RandomFailure(Duration.ofSeconds(20))));
            sim.runFor(Duration.ofMinutes(5));
            SimulationSummary s = sim.summary();
            assertEquals(Duration.ofMinutes(5), s.simulated());
            assertEquals(3, s.instances());
            assertEquals(s.restarts(), sim.transitionsInto(RESTARTING));
            assertTrue(s.failures() >= s.restarts());
            assertEquals(3, s.finalStates().values().stream().mapToInt(Integer::intValue).sum());
            assertTrue(s.format().contains("simulated estimates"));
        }
    }
}
