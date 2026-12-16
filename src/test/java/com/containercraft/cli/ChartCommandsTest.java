package com.containercraft.cli;

import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.RunMetrics;
import com.containercraft.evaluation.SchedulingReport;
import com.containercraft.evaluation.StrategyResult;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 8: charts from saved reports, and scheduler comparisons over several seeds. */
class ChartCommandsTest {

    private Path dir;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-chart-test");
    }

    @AfterEach
    void tearDown() throws IOException {
        TestFiles.deleteRecursively(dir);
    }

    private static String[] run(BiFunction<PrintStream, PrintStream, Integer> command) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = command.apply(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new String[]{String.valueOf(code), out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8)};
    }

    private static RunMetrics run(long seed, long downtimeS, int wasted, int unrecovered, long... rec) {
        List<Duration> r = java.util.Arrays.stream(rec).mapToObj(Duration::ofSeconds).toList();
        return new RunMetrics(seed, Duration.ofMinutes(10), Duration.ofSeconds(downtimeS), 5, 5, wasted, 0, r, r.size(),
                unrecovered, 5);
    }

    @Test
    void aComparisonReportBecomesOneChartPerMetric() throws IOException {
        ComparisonReport r = new ComparisonReport("cmp", Instant.EPOCH, "chaos", "s", Map.of(), List.of(1L, 2L), List.of(
                new StrategyResult("always", List.of(run(1, 30, 4, 0, 3), run(2, 50, 6, 0, 5))),
                new StrategyResult("backoff", List.of(run(1, 300, 1, 1), run(2, 200, 2, 0, 40)))), List.of());
        r.write(dir);
        String[] res = run((o, e) -> ChartCli.chart(new String[]{dir.resolve("cmp.json").toString()}, o, e));
        assertEquals("0", res[0], res[2]);
        Path charts = dir.resolve("charts");
        for (String name : List.of("downtime", "wasted-restarts", "crash-loops", "recovery-success", "mttr")) {
            assertTrue(Files.exists(charts.resolve("cmp-" + name + ".svg")), name + "\n" + res[1]);
        }
        String downtime = Files.readString(charts.resolve("cmp-downtime.svg"), StandardCharsets.UTF_8);
        assertTrue(downtime.contains("downtime (minutes;"), "250 s max -> minutes");
        assertTrue(downtime.contains("always: mean 40s (min 30s, max 50s)"), downtime);
        assertTrue(downtime.contains("Mean of 2 runs (seeds 1-2)"), downtime);
        String wasted = Files.readString(charts.resolve("cmp-wasted-restarts.svg"), StandardCharsets.UTF_8);
        assertTrue(wasted.contains("always: mean 5.0 wasted restarts per run (min 4, max 6)"), wasted);
    }

    @Test
    void chartsThatDoNotApplyAreSkippedWithAReason() throws IOException {
        RunMetrics quiet = new RunMetrics(1, Duration.ofMinutes(1), Duration.ZERO, 0, 0, 0, 0, List.of(), 0, 0, 0);
        new ComparisonReport("q", Instant.EPOCH, "chaos", "s", Map.of(), List.of(1L), List.of(
                new StrategyResult("always", List.of(quiet)), new StrategyResult("backoff", List.of(run(1, 9, 0, 1)))),
                List.of()).write(dir);
        String[] res = run((o, e) -> ChartCli.chart(new String[]{dir.resolve("q.json").toString(), "--out",
                dir.resolve("c").toString()}, o, e));
        assertEquals("0", res[0], res[2]);
        assertTrue(res[1].contains("no recovery-success chart") && res[1].contains("no MTTR chart"), res[1]);
        assertEquals(3, Files.list(dir.resolve("c")).count());
        assertTrue(run((o, e) -> ChartCli.chart(new String[]{}, o, e))[2].contains("usage: chart"));
        assertEquals("2", run((o, e) -> ChartCli.chart(new String[]{dir.resolve("none.json").toString()}, o, e))[0]);
    }

    @Test
    void schedulerComparisonOverSeveralSeedsIsReportedAndCharted() throws IOException {
        String[] res = run((o, e) -> SimulationCli.compareSchedulers(new String[]{"--runs", "3", "--requests", "10",
                "--report-dir", dir.toString(), "--id", "s3"}, o, e));
        assertEquals("0", res[0], res[2]);
        assertTrue(res[1].contains("summary over 3 seed(s):"), res[1]);
        SchedulingReport r = SchedulingReport.read(dir.resolve("s3.json"));
        assertEquals(9, r.rows().size(), "3 seeds x 3 schedulers");
        assertEquals(List.of("round-robin", "least-loaded", "bin-packing"), r.schedulers());
        assertEquals(List.of(42L, 43L, 44L), r.rowsOf("bin-packing").stream().map(SchedulingReport.Row::seed).toList());
        assertEquals(r, SchedulingReport.fromJson(r.toJson()), "JSON round trip");
        assertEquals(10, Files.readAllLines(dir.resolve("s3.csv")).size(), "header + 9 rows");
        String[] chart = run((o, e) -> ChartCli.chart(new String[]{dir.resolve("s3.json").toString()}, o, e));
        assertEquals("0", chart[0], chart[2]);
        assertEquals(4, Files.list(dir.resolve("charts")).count());
        assertTrue(Files.readString(dir.resolve("charts").resolve("s3-load-imbalance.svg"), StandardCharsets.UTF_8)
                .contains("Mean of 3 seeds"));
    }
}
