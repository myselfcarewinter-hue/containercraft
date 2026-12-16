package com.containercraft.cli;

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
import java.util.List;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 6 commands: shell parsing, and the offline events / incidents / incident commands. */
class IncidentCommandsTest {

    private Path dir;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-incident-cli");
    }

    @AfterEach
    void tearDown() throws IOException {
        TestFiles.deleteRecursively(dir);
    }

    @Test
    void shellParsesTheEventAndIncidentCommands() throws Exception {
        assertEquals(new Command.Events(null, 30), CommandParser.parse("events"));
        assertEquals(new Command.Events("web", 5), CommandParser.parse("events web --last 5"));
        assertEquals(new Command.Events(null, 0), CommandParser.parse("events --last 0"));
        assertEquals(new Command.Incidents(), CommandParser.parse("incidents"));
        assertEquals(new Command.IncidentShow("INC-001"), CommandParser.parse("incident show INC-001"));
        assertEquals(new Command.IncidentReplay("INC-002", List.of("always", "backoff"), Duration.ofMinutes(5)),
                CommandParser.parse("incident replay INC-002 --compare always --compare backoff --duration 5m"));
        assertEquals(new Command.IncidentReplay("INC-002", List.of(), null), CommandParser.parse("incident replay INC-002"));
        for (String bad : List.of("incident", "incident replay", "incident show", "incident fix INC-001",
                "incident show INC-001 extra", "incident replay INC-001 --bogus x", "events --last -1",
                "events a b", "incidents now", "incident replay INC-001 --duration soon")) {
            assertThrows(CommandParseException.class, () -> CommandParser.parse(bad), bad);
        }
    }

    private static String[] run(BiFunction<PrintStream, PrintStream, Integer> command) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = command.apply(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new String[]{String.valueOf(code), out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8)};
    }

    private Path recordChaosRun() {
        Path log = dir.resolve("chaos.jsonl");
        String[] r = run((o, e) -> SimulationCli.chaos(new String[]{"--workloads", "1", "--instances", "2",
                "--duration", "10m", "--scenario", "repeated-failure:target=svc-1-1,times=4,every=5s,at=1m",
                "--save-events", log.toString()}, o, e));
        assertEquals("0", r[0], r[2]);
        assertTrue(r[1].contains("events written to"), r[1]);
        return log;
    }

    @Test
    void offlineCommandsReadASavedSimulationLog() {
        Path log = recordChaosRun();
        String[] list = run((o, e) -> IncidentCli.incidents(new String[]{"--log", log.toString()}, o, e));
        assertEquals("0", list[0], list[2]);
        assertTrue(list[1].contains("INC-001") && list[1].contains("RESOLVED") && list[1].contains("REPEATED_FAILURE"),
                list[1]);

        String[] show = run((o, e) -> IncidentCli.incident(new String[]{"show", "INC-001", "--log", log.toString()}, o, e));
        assertEquals("0", show[0], show[2]);
        assertTrue(show[1].contains("experiment:     chaos-42") && show[1].contains("timeline:"), show[1]);

        String[] replay = run((o, e) -> IncidentCli.incident(new String[]{"replay", "INC-001", "--log", log.toString(),
                "--compare", "always:delay=1s"}, o, e));
        assertEquals("0", replay[0], replay[2]);
        assertTrue(replay[1].contains("the replay reproduces the recording within the tolerances"), replay[1]);
        assertTrue(replay[1].contains("always:delay=1s"), replay[1]);

        String[] events = run((o, e) -> IncidentCli.events(new String[]{"--log", log.toString(), "--last", "3"}, o, e));
        assertEquals("0", events[0], events[2]);
        assertEquals(3, events[1].lines().count(), events[1]);
        assertTrue(events[1].contains("SIMULATION_ENDED"), "the end marker is the last event");
    }

    @Test
    void mistakesAreExplained() {
        String[] none = run((o, e) -> IncidentCli.incidents(new String[]{"--data", dir.resolve("nothing").toString()}, o, e));
        assertEquals("2", none[0]);
        assertTrue(none[2].contains("no event log at"), none[2]);

        Path log = recordChaosRun();
        String[] missing = run((o, e) -> IncidentCli.incident(new String[]{"show", "INC-999", "--log", log.toString()}, o, e));
        assertEquals("2", missing[0]);
        assertTrue(missing[2].contains("no incident 'INC-999'"), missing[2]);

        String[] again = run((o, e) -> SimulationCli.chaos(new String[]{"--save-events", log.toString()}, o, e));
        assertEquals("2", again[0]);
        assertTrue(again[2].contains("already exists"), "an existing log is never overwritten: " + again[2]);

        String[] compare = run((o, e) -> SimulationCli.chaos(new String[]{"--compare", "always",
                "--save-events", dir.resolve("x.jsonl").toString()}, o, e));
        assertEquals("2", compare[0]);
        assertTrue(compare[2].contains("without --compare"), compare[2]);

        String[] usage = run((o, e) -> IncidentCli.incident(new String[]{"replay"}, o, e));
        assertEquals("2", usage[0]);
        assertTrue(usage[2].contains("usage: incident show"), usage[2]);
    }
}
