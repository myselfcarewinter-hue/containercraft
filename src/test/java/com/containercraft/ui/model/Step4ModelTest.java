package com.containercraft.ui.model;

import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.RunMetrics;
import com.containercraft.evaluation.SchedulingReport;
import com.containercraft.evaluation.StrategyResult;
import com.containercraft.simulation.SimulationSetup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GUI step 4 view-models: Chaos Lab form, simulation runs, report list/rows and scheduler charts. */
class Step4ModelTest {

    @TempDir
    Path dir;

    private static SimulationSetup setup() {
        return new SimulationSetup(42, 3, 0, 0, "least-loaded", 2, 2, "none", Duration.ofSeconds(2));
    }

    @Test
    void everyScenarioExampleIsValidAndTargetsAreListed() {
        for (ChaosForm.ScenarioType t : ChaosForm.ScenarioType.values()) {
            String ex = t.example("svc-2", "svc-2-1", "node-1");
            assertTrue(ChaosForm.check(ex).isEmpty(), t + ": " + ex + " -> " + ChaosForm.check(ex));
        }
        assertTrue(ChaosForm.check("crash:target=svc-1-1").isPresent(), "missing 'at'");
        assertTrue(ChaosForm.check("explode:target=svc-1").isPresent(), "unknown type");
        assertEquals(List.of("svc-1", "svc-2", "svc-1-1", "svc-1-2", "svc-2-1", "svc-2-2"), ChaosForm.targets(2, 2));
        assertEquals("svc-2", ChaosForm.workloadOf("svc-2-1"));
        assertEquals("svc-2-1", ChaosForm.instanceOf("svc-2"));
        assertEquals("svc-2-2", ChaosForm.instanceOf("svc-2-2"));
    }

    @Test
    void chaosRunIsRepeatableAndReportsProgress() {
        List<String> sc = List.of("repeated-failure:target=svc-1-1,times=3,every=10s,at=20s");
        List<Double> progress = new ArrayList<>();
        SimRuns.ChaosRun a = SimRuns.chaos(setup(), "always:delay=1s", Duration.ofMinutes(2), sc, 7, progress::add, () -> false);
        SimRuns.ChaosRun b = SimRuns.chaos(setup(), "always:delay=1s", Duration.ofMinutes(2), sc, 7, x -> { }, () -> false);
        assertEquals(SimRuns.STEPS, progress.size());
        assertEquals(1.0, progress.get(progress.size() - 1), 1e-9);
        assertEquals(3, a.injectedCrashes(), "three crashes injected into svc-1-1");
        assertEquals(a.injections(), b.injections(), "same seed, same experiment");
        assertEquals(a.workloads(), b.workloads());
        assertEquals(3, a.cluster().nodes().size());
        int placed = a.cluster().nodes().stream().mapToInt(n -> n.instances().size()).sum();
        assertEquals(4, placed, "2 workloads x 2 instances are placed at the end");
    }

    @Test
    void aRunCanBeCancelled() {
        assertThrows(CancellationException.class, () -> SimRuns.cluster(setup(), "on-failure", Duration.ofMinutes(5),
                x -> { }, () -> true));
    }

    @Test
    void schedulerComparisonHasEverySchedulerForEverySeed() {
        SchedulingReport r = SimRuns.schedulers(4, 12, 42, 3, "sched-test");
        assertEquals(List.of("round-robin", "least-loaded", "bin-packing").stream().sorted().toList(),
                r.schedulers().stream().sorted().toList());
        assertEquals(9, r.rows().size());
        List<PolicyCharts.Chart> charts = ReportModel.schedulingCharts(r);
        assertEquals(4, charts.size());
        for (PolicyCharts.Chart c : charts) {
            assertEquals(1, c.bars().stream().filter(PolicyCharts.Bar::best).count(), c.title() + ": one best");
        }
        PolicyCharts.Chart imbalance = charts.get(3);
        double best = imbalance.bars().stream().filter(PolicyCharts.Bar::best).findFirst().orElseThrow().value();
        assertTrue(imbalance.bars().stream().allMatch(b -> b.value() >= best), "imbalance: lower is better");
    }

    private static RunMetrics run(long downtimeS, long... rec) {
        List<Duration> r = java.util.Arrays.stream(rec).mapToObj(Duration::ofSeconds).toList();
        return new RunMetrics(1, Duration.ofMinutes(10), Duration.ofSeconds(downtimeS), 5, 5, 1, 0, r, r.size(), 0, 2);
    }

    @Test
    void reportListReadsBothKindsNewestFirstAndKeepsUnreadableFiles() throws IOException {
        ComparisonReport old = new ComparisonReport("cmp-old", Instant.parse("2026-12-01T10:00:00Z"), "chaos", "s",
                Map.of(), List.of(1L), List.of(new StrategyResult("always", List.of(run(30, 3)))), List.of());
        old.write(dir);
        SchedulingReport sched = SimRuns.schedulers(2, 4, 1, 1, "sched-new");
        sched.write(dir);
        Files.writeString(dir.resolve("broken.json"), "{ not json");
        List<ReportModel.Entry> list = ReportModel.list(dir);
        assertEquals(3, list.size());
        assertEquals("sched-new", list.get(0).title(), "newest first");
        assertEquals(ReportModel.Kind.SCHEDULERS, list.get(0).kind());
        assertEquals(ReportModel.Kind.STRATEGIES, list.get(1).kind());
        assertTrue(list.get(1).summary().contains("1 strategies x 1 run(s), chaos experiment"), list.get(1).summary());
        assertEquals(ReportModel.Kind.UNREADABLE, list.get(2).kind());
        assertTrue(ReportModel.list(dir.resolve("missing")).isEmpty());
    }

    @Test
    void strategyRowsFormatMeansAndDashes() {
        ComparisonReport r = new ComparisonReport("cmp", Instant.EPOCH, "chaos", "s", Map.of(), List.of(1L, 2L), List.of(
                new StrategyResult("always", List.of(run(30, 3), run(50, 5))),
                new StrategyResult("never-recovers", List.of(run(600), run(600)))), List.of());
        List<ReportModel.StrategyRow> rows = ReportModel.rows(r);
        assertEquals("40s", rows.get(0).downtime().replace(".0s", "s"));
        assertEquals("100%", rows.get(0).success());
        assertEquals("-", rows.get(1).mttr(), "nothing recovered: no MTTR");
        assertFalse(rows.get(1).availability().isBlank());
    }

    @Test
    void localNodeCountsOnlyRunningInstances() {
        assertEquals(new SimRuns.LocalNode(0, 0, 0, 0), SimRuns.local(List.of()));
    }
}
