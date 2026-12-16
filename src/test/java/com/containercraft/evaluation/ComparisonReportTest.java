package com.containercraft.evaluation;

import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 7: combining runs, and the JSON/CSV report files. */
class ComparisonReportTest {

    private Path dir;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-report-test");
    }

    @AfterEach
    void tearDown() throws IOException {
        TestFiles.deleteRecursively(dir);
    }

    private static RunMetrics run(long seed, long downtimeS, int failures, int wasted, int unrecovered, long... rec) {
        List<Duration> r = java.util.Arrays.stream(rec).mapToObj(Duration::ofSeconds).toList();
        int inWindow = (int) r.stream().filter(d -> d.compareTo(Duration.ofMinutes(5)) <= 0).count();
        return new RunMetrics(seed, Duration.ofSeconds(600), Duration.ofSeconds(downtimeS), failures, failures, wasted,
                failures > 3 ? 1 : 0, r, inWindow, unrecovered, failures);
    }

    private static ComparisonReport sample() {
        Map<String, String> config = new LinkedHashMap<>();
        config.put("scenario detail", "repeated, \"quoted\"");
        return new ComparisonReport("unit-1", Instant.parse("2026-12-10T08:00:00Z"), "chaos", "two strategies",
                config, List.of(7L, 8L), List.of(
                new StrategyResult("always:delay=1s", List.of(run(7, 30, 4, 3, 0, 3, 13), run(8, 10, 2, 1, 0, 3))),
                new StrategyResult("backoff:initial=1s,max=30s", List.of(run(7, 300, 3, 2, 1), run(8, 60, 2, 1, 0, 400)))),
                List.of("a note"));
    }

    @Test
    void runsAreCombinedAsDocumented() {
        StrategyResult a = sample().results().get(0);
        assertEquals(Duration.ofSeconds(20), a.meanDowntime(), "(30 + 10) / 2");
        assertEquals(Duration.ofSeconds(10), a.minDowntime());
        assertEquals(Duration.ofSeconds(30), a.maxDowntime());
        assertEquals(List.of(Duration.ofSeconds(3), Duration.ofSeconds(3), Duration.ofSeconds(13)), a.recoveries());
        assertEquals(Optional.of(Duration.ofMillis(6333)), a.mttr(), "(3 + 13 + 3) / 3, pooled over runs");
        assertEquals(Optional.of(Duration.ofSeconds(3)), a.medianRecovery(), "median of 3, 3, 13");
        assertEquals(Optional.of(1.0), a.recoverySuccessRate());
        assertEquals(2.0, a.meanWastedRestarts(), 1e-9);
        assertEquals(1.0 - 20.0 / 600, a.meanAvailability(), 1e-9);

        StrategyResult b = sample().results().get(1);
        assertEquals(Optional.of(0.0), b.recoverySuccessRate(), "400 s is outside 5 min, 1 unrecovered: 0 of 2");
        assertEquals(Optional.of(Duration.ofSeconds(400)), b.medianRecovery());
        assertEquals(0.5, a.meanCrashLoopEntries(), 1e-9, "a: runs with 4 and 2 failures, the helper counts a loop above 3");
        assertEquals(0.0, b.meanCrashLoopEntries(), 1e-9);
    }

    @Test
    void jsonRoundTripGivesTheSameReport() throws IOException {
        ComparisonReport r = sample();
        ComparisonReport back = ComparisonReport.fromJson(r.toJson());
        assertEquals(r, back);
        assertTrue(r.toJson().contains("\"meanDowntimeMs\" : 20000"), r.toJson());
        ComparisonReport none = new ComparisonReport("n", Instant.EPOCH, "chaos", "s", Map.of(), List.of(1L),
                List.of(new StrategyResult("x", List.of(run(1, 5, 0, 0, 0)))), List.of());
        assertTrue(none.toJson().contains("\"mttrMs\" : null"), "a missing value is null in JSON: " + none.toJson());
        assertEquals(none, ComparisonReport.fromJson(none.toJson()));
    }

    @Test
    void csvQuotesStrategiesWithCommasAndLeavesMissingValuesEmpty() {
        ComparisonReport r = new ComparisonReport("u", Instant.EPOCH, "chaos", "s", Map.of(), List.of(1L),
                List.of(new StrategyResult("backoff:initial=1s,max=30s", List.of(run(1, 50, 0, 0, 0)))), List.of());
        String[] lines = r.toCsv().split("\n");
        assertEquals(2, lines.length);
        assertTrue(lines[1].startsWith("u,chaos,\"backoff:initial=1s,max=30s\",1,50000,50000,50000,"), lines[1]);
        assertTrue(lines[1].contains(",,,,"), "mttr, median and success are empty: " + lines[1]);
        assertEquals("\"a \"\"b\"\", c\"", ComparisonReport.csv("a \"b\", c"));
        String runs = sample().runsCsv();
        assertEquals(5, runs.split("\n").length, "header + 2 strategies x 2 runs");
        assertTrue(runs.contains(",3000 13000\n"), "recovery times of seed 7, space-separated: " + runs);
    }

    @Test
    void filesAreWrittenOnceAndReadBack() throws IOException {
        ComparisonReport r = sample();
        List<Path> files = r.write(dir);
        assertEquals(List.of("unit-1.json", "unit-1.csv", "unit-1-runs.csv"),
                files.stream().map(p -> p.getFileName().toString()).toList());
        assertEquals(r, ComparisonReport.read(files.get(0)));
        assertThrows(IOException.class, () -> r.write(dir), "never overwrites");
        assertEquals("unit-1-2", ComparisonReport.freeId(dir, "unit-1"));
        assertEquals("other", ComparisonReport.freeId(dir, "other"));
        assertTrue(Files.readString(files.get(1), StandardCharsets.UTF_8).startsWith("report,kind,strategy,runs,"));
    }

    @Test
    void badFilesAreRejectedClearly() {
        assertTrue(assertThrows(IOException.class, () -> ComparisonReport.fromJson("{\"reportVersion\": 9}"))
                .getMessage().contains("unsupported report version 9"));
        assertTrue(assertThrows(IOException.class, () -> ComparisonReport.fromJson("{\"kind\":\"scheduling\"}"))
                .getMessage().contains("scheduling report"));
        assertThrows(IOException.class, () -> ComparisonReport.fromJson("not json"));
        assertThrows(IllegalArgumentException.class, () -> new ComparisonReport("bad id/..", Instant.EPOCH, "chaos", "s",
                Map.of(), List.of(), List.of(new StrategyResult("x", List.of(run(1, 1, 0, 0, 0)))), List.of()));
    }
}
