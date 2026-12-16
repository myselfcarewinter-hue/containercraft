package com.containercraft.cli;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 5 commands: shell parsing of metrics / chaos-crash, and the offline chaos command. */
class ChaosCommandsTest {

    @Test
    void shellParsesMetricsAndChaosCrash() throws Exception {
        assertEquals(new Command.Metrics(null), CommandParser.parse("metrics"));
        assertEquals(new Command.Metrics("api"), CommandParser.parse("metrics api"));
        assertEquals(new Command.ChaosCrash("api-1", false), CommandParser.parse("chaos-crash api-1"));
        assertEquals(new Command.ChaosCrash("api-1", true), CommandParser.parse("chaos-crash api-1 --confirm"));
        assertThrows(CommandParseException.class, () -> CommandParser.parse("chaos-crash"));
        assertThrows(CommandParseException.class, () -> CommandParser.parse("chaos-crash api-1 --yes"));
        assertThrows(CommandParseException.class, () -> CommandParser.parse("metrics a b"));
    }

    private static String[] run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = SimulationCli.chaos(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new String[]{String.valueOf(code), out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8)};
    }

    @Test
    void chaosCommandPrintsInjectionsMetricsAndNodesAndIsRepeatable() {
        String[] a = run("--duration", "3m", "--scenario", "crash:target=svc-1-1,at=30s",
                "--scenario", "random-crash:p=0.05,every=5s", "--chaos-seed", "9");
        String[] b = run("--duration", "3m", "--scenario", "crash:target=svc-1-1,at=30s",
                "--scenario", "random-crash:p=0.05,every=5s", "--chaos-seed", "9");
        assertEquals("0", a[0], a[2]);
        assertEquals(a[1], b[1], "same experiment, same output");
        assertTrue(a[1].contains("+00:00:30.000  crash            svc-1-1    killed"), a[1]);
        assertTrue(a[1].contains("WORKLOAD") && a[1].contains("MEAN-LOAD"), a[1]);
        assertTrue(a[1].contains("no operating-system process is touched"), a[1]);
    }

    @Test
    void compareModeRunsTheSameExperimentForEachStrategy() {
        String[] r = run("--workloads", "1", "--instances", "1", "--duration", "5m",
                "--scenario", "repeated-failure:target=svc-1-1,times=6,every=5s,at=10s",
                "--compare", "always:delay=1s", "--compare", "backoff:initial=1s,attempts=3");
        assertEquals("0", r[0], r[2]);
        assertTrue(r[1].contains("always:delay=1s") && r[1].contains("backoff:initial=1s,attempts=3"), r[1]);
        assertTrue(r[1].contains("INJECTED"), r[1]);
    }

    @Test
    void badInputIsExplained() {
        assertTrue(run("--scenario", "explode:at=1s")[2].contains("unknown scenario 'explode'"));
        assertTrue(run("--scenario", "crash:target=nobody,at=1s")[2].contains("unknown target 'nobody'"));
        assertEquals("2", run("--compare")[0]);
        assertTrue(run("--timeline-x", "1")[2].contains("unknown option --timeline-x"));
    }
}
