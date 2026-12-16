package com.containercraft.simulation;

import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.model.WorkerNode;
import com.containercraft.runner.ExitInfo;
import com.containercraft.runner.LaunchException;
import com.containercraft.runner.RunHandle;
import com.containercraft.runner.RunnerKind;
import com.containercraft.scheduler.LeastLoadedScheduler;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class SimulatedRunnerTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final VirtualClock clock = new VirtualClock(T0);
    private final SimulationEngine engine = new SimulationEngine(clock);
    private final Cluster cluster = new Cluster(List.of(new WorkerNode("n1", 1000, 1024)), new LeastLoadedScheduler());
    private final SimulatedRunner runner = new SimulatedRunner(engine, cluster, 7);

    private static WorkloadConfig cfg(String name, int cpu, int mem) {
        return WorkloadConfig.builder(name).command("simulated").resources(new ResourceConfig(cpu, mem)).build();
    }

    @Test
    void startPlacesOnANodeAndHandleIsHonestlySimulated() throws Exception {
        RunHandle h = runner.start(cfg("api", 400, 256), "api-1");
        assertEquals(RunnerKind.SIMULATED, h.kind());
        assertTrue(h.pid().isEmpty());
        assertTrue(h.snapshot().isEmpty());
        assertTrue(h.stdoutLog().isEmpty());
        assertTrue(h.isAlive());
        assertEquals(400, cluster.nodes().get(0).usedCpu());
        assertEquals("n1", ((SimulatedRunner.Handle) h).node().id());
    }

    @Test
    void noRoomMeansLaunchExceptionAndAFreedNodeAcceptsAgain() throws Exception {
        RunHandle a = runner.start(cfg("big", 800, 512), "big-1");
        LaunchException e = assertThrows(LaunchException.class, () -> runner.start(cfg("big", 800, 512), "big-2"));
        assertTrue(e.getMessage().contains("no node can fit big-2"), e.getMessage());
        assertEquals(1, cluster.rejections());
        a.stop(Duration.ofSeconds(1));
        assertEquals(0, cluster.nodes().get(0).usedCpu(), "resources released on stop");
        assertTrue(runner.start(cfg("big", 800, 512), "big-2").isAlive());
    }

    @Test
    void crashHappensAfterStartupPlusTimeToFailureAndFreesTheNode() throws Exception {
        runner.define("flaky", SimulatedWorkload.service(Duration.ofSeconds(2),
                new FailureModel.CrashLoop(Duration.ofSeconds(3), Duration.ofMinutes(10))));
        SimulatedRunner.Handle h = (SimulatedRunner.Handle) runner.start(cfg("flaky", 100, 64), "flaky-1");
        List<ExitInfo> exits = new ArrayList<>();
        h.onExit().thenAccept(exits::add);

        engine.runFor(Duration.ofSeconds(1));
        assertFalse(h.isReady(), "still starting");
        engine.runFor(Duration.ofSeconds(1));
        assertTrue(h.isReady());
        engine.runFor(Duration.ofMillis(2999));
        assertTrue(h.isAlive());
        engine.runFor(Duration.ofMillis(1));

        assertEquals(1, exits.size());
        ExitInfo x = exits.get(0);
        assertEquals(1, x.exitCode());
        assertFalse(x.stopRequested());
        assertEquals(Duration.ofSeconds(5), x.uptime());
        assertEquals(0, cluster.nodes().get(0).instanceCount());
        assertEquals(0, runner.liveCount());
    }

    @Test
    void jobFinishesWithExitCodeZero() throws Exception {
        runner.define("batch", SimulatedWorkload.job(Duration.ZERO, Duration.ofSeconds(30), FailureModel.none()));
        RunHandle h = runner.start(cfg("batch", 100, 64), "batch-1");
        engine.runFor(Duration.ofMinutes(1));
        ExitInfo x = h.onExit().join();
        assertEquals(0, x.exitCode());
        assertEquals(Duration.ofSeconds(30), x.uptime());
    }

    @Test
    void stopIsRequestedAndCancelsThePlannedCrash() throws Exception {
        runner.define("flaky", SimulatedWorkload.service(Duration.ZERO,
                new FailureModel.CrashLoop(Duration.ofSeconds(3), Duration.ofMinutes(10))));
        RunHandle h = runner.start(cfg("flaky", 100, 64), "flaky-1");
        engine.runFor(Duration.ofSeconds(1));
        ExitInfo x = h.stop(Duration.ofSeconds(5));
        assertTrue(x.stopRequested());
        assertEquals(0, engine.pendingEvents(), "the planned crash event was cancelled");
        assertSame(x, h.stop(Duration.ZERO), "stopping twice returns the first result");
    }

    @Test
    void killAndChaosFailAreUnrequestedFailures() throws Exception {
        RunHandle a = runner.start(cfg("s", 100, 64), "s-1");
        a.kill();
        ExitInfo k = a.onExit().join();
        assertEquals(137, k.exitCode());
        assertTrue(k.isFailure());

        SimulatedRunner.Handle b = (SimulatedRunner.Handle) runner.start(cfg("s", 100, 64), "s-2");
        b.fail(42);
        assertEquals(42, b.onExit().join().exitCode());
        assertTrue(runner.handle("s-2").isEmpty());
    }

    @Test
    void sameSeedInstanceAndRunGiveTheSameDrawsDifferentRunsDiffer() {
        FailureModel m = new FailureModel.RandomFailure(Duration.ofMinutes(2));
        Optional<Duration> a = m.timeToFailure(Duration.ZERO, new SplittableRandom(SimulatedRunner.runSeed(42, "api-1", 1)));
        Optional<Duration> b = m.timeToFailure(Duration.ZERO, new SplittableRandom(SimulatedRunner.runSeed(42, "api-1", 1)));
        Optional<Duration> c = m.timeToFailure(Duration.ZERO, new SplittableRandom(SimulatedRunner.runSeed(42, "api-1", 2)));
        Optional<Duration> d = m.timeToFailure(Duration.ZERO, new SplittableRandom(SimulatedRunner.runSeed(43, "api-1", 1)));
        assertEquals(a, b);
        assertNotEquals(a, c);
        assertNotEquals(a, d);
    }

    @Test
    void randomFailureAverageIsCloseToMttf() {
        FailureModel m = new FailureModel.RandomFailure(Duration.ofSeconds(100));
        SplittableRandom rng = new SplittableRandom(1);
        double sum = 0;
        int n = 20_000;
        for (int i = 0; i < n; i++) {
            sum += m.timeToFailure(Duration.ZERO, rng).orElseThrow().toMillis();
        }
        double meanSeconds = sum / n / 1000;
        assertEquals(100, meanSeconds, 5, "mean was " + meanSeconds);
    }

    @Test
    void failureModelTextFormsParseAndBadOnesAreExplained() {
        assertEquals(new FailureModel.None(), FailureModel.parse("none"));
        assertEquals(new FailureModel.RandomFailure(Duration.ofMinutes(2)), FailureModel.parse("random:mttf=2m"));
        assertEquals(new FailureModel.CrashLoop(Duration.ofSeconds(3), Duration.ofMinutes(5)),
                FailureModel.parse("crash-loop:after=3s,until=5m"));
        assertEquals("crash-loop:after=3s,until=5m", FailureModel.parse("crash-loop:after=3s,until=5m").describe());
        assertThrows(IllegalArgumentException.class, () -> FailureModel.parse("random"));
        assertThrows(IllegalArgumentException.class, () -> FailureModel.parse("random:mttf=0s"));
        assertThrows(IllegalArgumentException.class, () -> FailureModel.parse("crash-loop:after=3s"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> FailureModel.parse("meteor"));
        assertTrue(e.getMessage().contains("crash-loop"));
        // The crash-loop fault ends: a run that becomes ready after 'until' does not fail.
        FailureModel cl = FailureModel.parse("crash-loop:after=3s,until=5m");
        assertTrue(cl.timeToFailure(Duration.ofMinutes(4), new SplittableRandom(1)).isPresent());
        assertTrue(cl.timeToFailure(Duration.ofMinutes(5), new SplittableRandom(1)).isEmpty());
    }

    @Test
    void closeStopsEverythingAndRefusesNewStarts() throws Exception {
        RunHandle h = runner.start(cfg("s", 100, 64), "s-1");
        runner.close();
        assertTrue(h.onExit().join().stopRequested());
        assertThrows(LaunchException.class, () -> runner.start(cfg("s", 100, 64), "s-2"));
    }
}
