package com.containercraft.cli;

import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.Weights;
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
import java.util.List;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 7 commands: shell parsing of recommend/approve/reject, and the offline compare/recommend/report. */
class EvaluationCommandsTest {

    private Path dir;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-eval-cli");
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

    @Test
    void shellParsesRecommendApproveAndReject() throws Exception {
        assertEquals(new Command.Recommend("web", null, List.of(), Weights.BALANCED), CommandParser.parse("recommend web"));
        assertEquals(new Command.Recommend("web", "INC-002", List.of("always", "backoff"), new Weights(1, 0, 0)),
                CommandParser.parse("recommend web --incident INC-002 --compare always --compare backoff --weights lowest-downtime"));
        assertEquals(new Command.Recommend("web", null, List.of(), new Weights(0.5, 0.5, 0)),
                CommandParser.parse("recommend web --weights 0.5,0.5,0"));
        assertEquals(new Command.Approve(), CommandParser.parse("approve"));
        assertEquals(new Command.Reject(), CommandParser.parse("reject"));
        for (String bad : List.of("recommend", "recommend --incident X", "recommend web --weights 1,2",
                "recommend web --frob x", "approve now", "reject it")) {
            assertThrows(CommandParseException.class, () -> CommandParser.parse(bad), bad);
        }
    }

    private String[] compareChaos(String... extra) {
        List<String> args = new java.util.ArrayList<>(List.of("--workloads", "1", "--instances", "2", "--duration", "5m",
                "--scenario", "repeated-failure:target=svc-1-1,times=5,every=5s,at=30s",
                "--compare", "always:delay=1s", "--compare", "backoff:initial=1s,attempts=3",
                "--report-dir", dir.toString()));
        args.addAll(List.of(extra));
        return run((o, e) -> EvaluationCli.compare(args.toArray(String[]::new), o, e));
    }

    @Test
    void compareWritesARepeatableReportThatRecommendAndReportRead() throws IOException {
        String[] a = compareChaos("--runs", "3", "--id", "first");
        String[] b = compareChaos("--runs", "3", "--id", "second");
        assertEquals("0", a[0], a[2]);
        assertTrue(a[1].contains("runs per strategy: 3 (seeds 42, 43, 44)"), a[1]);
        assertTrue(Files.exists(dir.resolve("first.json")) && Files.exists(dir.resolve("first.csv"))
                && Files.exists(dir.resolve("first-runs.csv")));
        ComparisonReport r1 = ComparisonReport.read(dir.resolve("first.json"));
        ComparisonReport r2 = ComparisonReport.read(dir.resolve("second.json"));
        assertEquals(r1.results(), r2.results(), "same options, same results");
        assertEquals(3, r1.results().get(0).runs().size());

        String[] rec = run((o, e) -> EvaluationCli.recommend(new String[]{"--report", dir.resolve("first.json").toString(),
                "--current", "backoff:initial=1s,attempts=3"}, o, e));
        assertEquals("0", rec[0], rec[2]);
        assertTrue(rec[1].contains("Recommended: "), rec[1]);
        assertTrue(rec[1].contains("Offline: nothing has been changed"), rec[1]);

        String[] list = run((o, e) -> EvaluationCli.report(new String[]{"--dir", dir.toString()}, o, e));
        assertEquals("0", list[0], list[2]);
        assertTrue(list[1].contains("first ") && list[1].contains("second ") && list[1].contains("3 run(s)"), list[1]);
        String[] show = run((o, e) -> EvaluationCli.report(new String[]{"first", "--dir", dir.toString()}, o, e));
        String printedByCompare = a[1].substring(a[1].indexOf("report first"), a[1].indexOf("\n[report] written"));
        assertEquals(printedByCompare.stripTrailing(), show[1].stripTrailing(),      // println adds \r on Windows
                "report shows the same text that compare printed");
    }

    @Test
    void compareAndRecommendWorkOnARecordedIncident() {
        Path log = dir.resolve("sim.jsonl");
        String[] chaos = run((o, e) -> SimulationCli.chaos(new String[]{"--workloads", "1", "--instances", "1",
                "--duration", "5m", "--strategy", "backoff:initial=1s,attempts=3",
                "--scenario", "repeated-failure:target=svc-1-1,times=6,every=5s,at=1m", "--save-events", log.toString()}, o, e));
        assertEquals("0", chaos[0], chaos[2]);
        String[] rec = run((o, e) -> EvaluationCli.recommend(new String[]{"--incident", "INC-001", "--log", log.toString(),
                "--compare", "always:delay=1s", "--report-dir", dir.toString()}, o, e));
        assertEquals("0", rec[0], rec[2]);
        assertTrue(rec[1].contains("replay of INC-001"), rec[1]);
        assertTrue(rec[1].contains("backoff:initial=1s,attempts=3 *"), "current strategy read from the log: " + rec[1]);
        assertTrue(Files.exists(dir.resolve("compare-svc-1-inc-001.json")));
    }

    @Test
    void mistakesAreExplained() {
        String[] none = run((o, e) -> EvaluationCli.recommend(new String[]{}, o, e));
        assertEquals("2", none[0]);
        assertTrue(none[2].contains("give --report FILE"), none[2]);
        String[] both = run((o, e) -> EvaluationCli.recommend(new String[]{"--report", "x.json", "--incident", "INC-1"}, o, e));
        assertTrue(both[2].contains("not both"), both[2]);
        String[] missing = run((o, e) -> EvaluationCli.recommend(new String[]{"--report", dir.resolve("nope.json").toString()}, o, e));
        assertEquals("1", missing[0]);
        String[] weights = run((o, e) -> EvaluationCli.recommend(new String[]{"--report", "x.json", "--weights", "0,0,0"}, o, e));
        assertTrue(weights[2].contains("not all zero"), weights[2]);
        String[] badStrategy = run((o, e) -> EvaluationCli.compare(new String[]{"--compare", "sometimes",
                "--report-dir", dir.toString()}, o, e));
        assertEquals("2", badStrategy[0]);
        assertTrue(badStrategy[2].contains("invalid strategy 'sometimes'"), badStrategy[2]);
        String[] wrongMix = run((o, e) -> EvaluationCli.compare(new String[]{"--incident", "INC-001", "--workloads", "3"}, o, e));
        assertTrue(wrongMix[2].contains("does not apply to --incident"), wrongMix[2]);
        assertEquals("0", compareChaos("--runs", "1", "--id", "once")[0]);
        String[] again = compareChaos("--runs", "1", "--id", "once");
        assertEquals("1", again[0]);
        assertTrue(again[2].contains("never overwritten"), again[2]);
        String[] empty = run((o, e) -> EvaluationCli.report(new String[]{"--dir", dir.resolve("none").toString()}, o, e));
        assertTrue(empty[1].contains("(no reports in"), empty[1]);
    }
}
