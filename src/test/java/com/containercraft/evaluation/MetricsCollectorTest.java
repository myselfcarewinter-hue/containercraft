package com.containercraft.evaluation;

import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.WorkerNode;
import com.containercraft.simulation.FailureModel;
import com.containercraft.simulation.SimulatedWorkload;
import com.containercraft.simulation.Simulation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Metric calculations checked against hand-computed "known test cases" (spec section 24). The
 * deterministic crash-loop failure model makes every timestamp exact.
 */
class MetricsCollectorTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private static WorkloadConfig cfg(String name, int instances, String strategy) {
        return WorkloadConfig.builder(name).command("simulated").desiredInstances(instances)
                .resources(new ResourceConfig(250, 256)).restartStrategy(strategy).build();
    }

    private static Instant t(int seconds) {
        return T0.plusSeconds(seconds);
    }

    /**
     * startup 1 s, each run crashes 4 s after it is ready until 20 s, always:delay=2s, 300 s observed.
     * Runs: ready 1 -> crash 5; restart 7, ready 8 -> crash 12; restart 14, ready 15 -> crash 19;
     * restart 21, ready 22 -> stable. Up: [1,5) [8,12) [15,19) [22,300] = 290 s, so downtime 10 s.
     */
    @Test
    void crashLoopThatRecoversKnownCase() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("api", 1, "always:delay=2s"), SimulatedWorkload.service(Duration.ofSeconds(1),
                    new FailureModel.CrashLoop(Duration.ofSeconds(4), Duration.ofSeconds(20))));
            sim.runFor(Duration.ofSeconds(300));
            WorkloadMetrics m = sim.workloadMetrics().get(0);

            assertEquals(Duration.ofSeconds(300), m.observed());
            assertEquals(Duration.ofSeconds(10), m.downtime());
            assertEquals(1 - 10.0 / 300, m.availability(), 1e-9);
            assertEquals(3, m.failures());
            assertEquals(3, m.restarts());
            assertEquals(2, m.wastedRestarts(), "restarts at 7 s and 14 s crashed again; the one at 21 s held");
            assertEquals(0, m.crashLoopEntries());
            assertEquals(1, m.episodes());
            assertEquals(1, m.recovered());
            assertEquals(Optional.of(Duration.ofSeconds(17)), m.mttr(), "first failure 5 s, stable from 22 s");
            assertEquals(Optional.of(Duration.ofSeconds(17)), m.medianRecovery());
            assertEquals(Optional.of(1.0), m.recoverySuccessRate());
        }
    }

    /**
     * startup 0, crash 1 s after start, backoff initial 1 s, 2 attempts, 600 s observed.
     * Up [0,1), crash; restart 2, up [2,3), crash; restart 5, up [5,6), crash; gives up -> CRASH_LOOP.
     */
    @Test
    void strategyThatGivesUpKnownCase() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("bad", 1, "backoff:initial=1s,attempts=2"), SimulatedWorkload.service(Duration.ZERO,
                    new FailureModel.CrashLoop(Duration.ofSeconds(1), Duration.ofHours(1))));
            sim.runFor(Duration.ofSeconds(600));
            WorkloadMetrics m = sim.workloadMetrics().get(0);

            assertEquals(Duration.ofSeconds(597), m.downtime());
            assertEquals(3, m.failures());
            assertEquals(2, m.restarts());
            assertEquals(2, m.wastedRestarts());
            assertEquals(1, m.crashLoopEntries());
            assertEquals(1, m.episodes());
            assertEquals(0, m.recovered());
            assertEquals(1, m.unrecovered(), "open since 1 s, longer than the 5 min recovery window");
            assertEquals(Optional.empty(), m.mttr());
            assertEquals(Optional.of(0.0), m.recoverySuccessRate());
        }
    }

    @Test
    void episodeYoungerThanTheRecoveryWindowIsPending() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("bad", 1, "backoff:initial=1s,attempts=2"), SimulatedWorkload.service(Duration.ZERO,
                    new FailureModel.CrashLoop(Duration.ofSeconds(1), Duration.ofHours(1))));
            sim.runFor(Duration.ofSeconds(60));
            WorkloadMetrics m = sim.workloadMetrics().get(0);
            assertEquals(1, m.pending());
            assertEquals(Optional.empty(), m.recoverySuccessRate(), "nothing decided yet");
        }
    }

    @Test
    void startupTimeCountsAsDowntimeAndAStableServiceHasNoEpisodes() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("slow", 2, "always"), SimulatedWorkload.service(Duration.ofSeconds(10), FailureModel.none()));
            sim.runFor(Duration.ofSeconds(60));
            WorkloadMetrics m = sim.workloadMetrics().get(0);
            assertEquals(Duration.ofSeconds(10), m.downtime());
            assertEquals(0, m.failures());
            assertEquals(0, m.episodes());
            assertEquals(Optional.empty(), m.recoverySuccessRate());
        }
    }

    @Test
    void manualStopAbandonsTheEpisodeAndPausesObservation() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("api", 1, "always:delay=5s"), SimulatedWorkload.service(Duration.ZERO,
                    new FailureModel.CrashLoop(Duration.ofSeconds(10), Duration.ofHours(1))));
            sim.runFor(Duration.ofSeconds(12));                // crash at 10 s, BACKOFF until 15 s
            sim.stop("api");
            sim.runFor(Duration.ofSeconds(48));
            WorkloadMetrics m = sim.workloadMetrics().get(0);
            assertEquals(1, m.abandoned());
            assertEquals(0, m.pending() + m.unrecovered());
            assertEquals(Duration.ofSeconds(2), m.downtime(), "down 10..12; the 48 s stopped by hand do not count");
            assertEquals(Duration.ofSeconds(12), m.observed(), "observation is paused while stopped");
            assertEquals(1.0 - 2.0 / 12, m.availability(), 1e-9);
        }
    }

    @Test
    void timeStoppedByHandBetweenTwoRunsIsNeitherDowntimeNorObserved() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("api", 1, "always:delay=5s"), SimulatedWorkload.service(Duration.ZERO,
                    new FailureModel.None()));
            sim.runFor(Duration.ofSeconds(20));                // up 0..20
            sim.stop("api");
            sim.runFor(Duration.ofSeconds(100));               // stopped 20..120
            sim.start("api");
            sim.runFor(Duration.ofSeconds(30));                // up again 120..150
            WorkloadMetrics m = sim.workloadMetrics().get(0);
            assertEquals(Duration.ZERO, m.downtime());
            assertEquals(Duration.ofSeconds(50), m.observed());
            assertEquals(1.0, m.availability(), 1e-9);
        }
    }

    @Test
    void downtimeSweepCountsTimeBelowTheDesiredNumber() {
        // desired 2: up intervals A [0,10), B [5,20), C [12,30) observed [0,40)
        // count: 0-5:1, 5-10:2, 10-12:1, 12-20:2, 20-30:1, 30-40:0 -> below 2 for 5+2+10+10 = 27 s
        List<Instant[]> ups = List.of(new Instant[]{t(0), t(10)}, new Instant[]{t(5), t(20)},
                new Instant[]{t(12), t(30)});
        assertEquals(Duration.ofSeconds(27), MetricsCollector.downtime(ups, 2, t(0), t(40)));
        assertEquals(Duration.ofSeconds(10), MetricsCollector.downtime(ups, 1, t(0), t(40)));
        assertEquals(Duration.ZERO, MetricsCollector.downtime(ups, 0, t(0), t(40)));
        assertEquals(Duration.ofSeconds(10), MetricsCollector.downtime(ups, 1, t(25), t(40)),
                "clipped to the window [25,40): C covers 25-30, down 30-40");
    }

    @Test
    void notificationsInTheWrongOrderOrTwiceAreCountedOnce() {
        Instant[] now = {t(0)};
        MetricsCollector c = new MetricsCollector(() -> now[0], MetricsCollector.Settings.DEFAULT);
        ProcessInstance inst = new ProcessInstance("x-1", "x");
        StateChange starting = inst.transitionTo(LifecycleState.STARTING, t(0), "start");
        StateChange running = inst.transitionTo(LifecycleState.RUNNING, t(0), "started");
        StateChange failed = inst.transitionTo(LifecycleState.FAILED, t(4), "exit code 1");

        c.onStateChanged(inst, failed);                        // arrives first, as in real mode
        c.onStateChanged(inst, starting);
        c.onStateChanged(inst, running);
        c.onStateChanged(inst, failed);                        // duplicate
        now[0] = t(10);
        WorkloadMetrics m = c.workload("x", 1);
        assertEquals(1, m.failures());
        assertEquals(1, m.episodes());
        assertEquals(Duration.ofSeconds(6), m.downtime(), "up [0,4) of [0,10)");
    }

    @Test
    void observationOfAWorkloadStartsAtItsFirstChangeNotAtCollectorStart() {
        Instant[] now = {t(0)};
        MetricsCollector c = new MetricsCollector(() -> now[0], MetricsCollector.Settings.DEFAULT);
        ProcessInstance inst = new ProcessInstance("late-1", "late");
        inst.transitionTo(LifecycleState.STARTING, t(100), "deploy");      // deployed 100 s after start
        StateChange running = inst.transitionTo(LifecycleState.RUNNING, t(100), "started");
        c.onStateChanged(inst, running);
        now[0] = t(160);
        WorkloadMetrics m = c.workload("late", 1);
        assertEquals(Duration.ofSeconds(60), m.observed());
        assertEquals(Duration.ZERO, m.downtime(), "the 100 s before deploy are not downtime");
    }

    @Test
    void nodeSamplesGiveTimeAveragesPeakAndOverloadShare() {
        MetricsCollector c = new MetricsCollector(() -> T0, MetricsCollector.Settings.DEFAULT);
        WorkerNode n = new WorkerNode("n1", 1000, 1000);
        n.place("a", new ResourceConfig(500, 200));           // load 0.5
        c.sampleNodes(List.of(n));
        n.setBackgroundLoad(0, 1000);                          // memory 1200/1000 -> load 1.2, overloaded
        c.sampleNodes(List.of(n));
        NodeMetrics m = c.nodes().get(0);
        assertEquals(2, m.samples());
        assertEquals(0.85, m.meanLoad(), 1e-9);
        assertEquals(1.2, m.peakLoad(), 1e-9);
        assertEquals(0.5, m.overloadedFraction(), 1e-9);
        assertEquals(0.0, c.meanLoadImbalance(), 1e-9, "one node: no imbalance");
    }

    @Test
    void tableFormatsNotApplicableValuesAsDash() {
        try (Simulation sim = new Simulation(Simulation.Settings.defaults())) {
            sim.deploy(cfg("ok", 1, "always"), SimulatedWorkload.STABLE);
            sim.runFor(Duration.ofSeconds(10));
            String table = WorkloadMetrics.table(sim.workloadMetrics());
            assertTrue(table.contains("WORKLOAD") && table.contains("ok"), table);
            assertTrue(table.contains(" - "), "MTTR not applicable: " + table);
        }
    }
}
