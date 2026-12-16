package com.containercraft.cli;

import com.containercraft.config.WorkloadConfig;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandParserTest {

    @Test
    void tokenizeHonoursQuotesAndKeepsBackslashes() throws Exception {
        assertEquals(List.of("deploy", "web", "--env", "MSG=hello world", "--", "python", "samples\\flaky.py"),
                CommandParser.tokenize("deploy web --env \"MSG=hello world\" -- python samples\\flaky.py"));
        assertEquals(List.of("a", "", "b c"), CommandParser.tokenize("a '' 'b c'"));
        assertThrows(CommandParseException.class, () -> CommandParser.tokenize("echo \"oops"));
    }

    @Test
    void parsesFullDeploy() throws Exception {
        Command c = CommandParser.parse(
                "deploy payment-service --instances 3 --dir samples --env MODE=test --strategy on-failure --grace 2 -- python app.py --port 8080");
        WorkloadConfig cfg = assertInstanceOf(Command.Deploy.class, c).config();
        assertEquals("payment-service", cfg.name());
        assertEquals(List.of("python", "app.py", "--port", "8080"), cfg.command());
        assertEquals(3, cfg.desiredInstances());
        assertEquals(Path.of("samples"), cfg.workingDirectory().orElseThrow());
        assertEquals(Map.of("MODE", "test"), cfg.environment());
        assertEquals("on-failure", cfg.restartStrategy());
        assertEquals(Duration.ofSeconds(2), cfg.stopGracePeriod());
    }

    @Test
    void deployErrorsAreExplained() {
        assertMessage("deploy web", "after '--'");
        assertMessage("deploy web --", "after '--'");
        assertMessage("deploy -- python a.py", "usage: deploy");
        assertMessage("deploy web --instances x -- a", "whole number");
        assertMessage("deploy web --color red -- a", "unknown deploy option");
        assertMessage("deploy Bad_Name -- a", "invalid workload: name must match");
        assertMessage("deploy web --env NOEQUALS -- a", "KEY=VALUE");
    }

    @Test
    void parsesSimpleCommands() throws Exception {
        assertEquals(new Command.ListAll(), CommandParser.parse("list"));
        assertEquals(new Command.ListAll(), CommandParser.parse("  PS  "));
        assertEquals(new Command.Status("web"), CommandParser.parse("status web"));
        assertEquals(new Command.Stop("web"), CommandParser.parse("stop web"));
        assertEquals(new Command.Start("web"), CommandParser.parse("start web"));
        assertEquals(new Command.Restart("web"), CommandParser.parse("restart web"));
        assertEquals(new Command.Remove("web"), CommandParser.parse("rm web"));
        assertEquals(new Command.Scale("web", 4), CommandParser.parse("scale web 4"));
        assertEquals(new Command.Sleep(500), CommandParser.parse("sleep 500"));
        assertEquals(new Command.Exit(), CommandParser.parse("quit"));
        assertEquals(new Command.Help(), CommandParser.parse("help"));
    }

    @Test
    void parsesLogsOptions() throws Exception {
        assertEquals(new Command.Logs("web", null, 20, false), CommandParser.parse("logs web"));
        assertEquals(new Command.Logs("web", "web-2", 5, true),
                CommandParser.parse("logs web --instance web-2 --lines 5 --stderr"));
        assertMessage("logs web --lines 0", "> 0");
    }

    @Test
    void blankLinesAndCommentsAreIgnored() throws Exception {
        assertNull(CommandParser.parse("   "));
        assertNull(CommandParser.parse("# a comment"));
    }

    @Test
    void wrongArgumentCountsAreRejected() {
        assertMessage("status", "usage: status <name>");
        assertMessage("stop a b", "usage: stop <name>");
        assertMessage("list extra", "takes no arguments");
        assertMessage("scale web", "usage: scale");
        assertMessage("frobnicate", "unknown command 'frobnicate'");
    }

    @Test
    void phase3CommandsAndOptions() throws Exception {
        Command.Deploy d = assertInstanceOf(Command.Deploy.class,
                CommandParser.parse("deploy api --strategy backoff:max=10s --health tcp:8080 -- python app.py"));
        assertEquals("backoff:max=10s", d.config().restartStrategy());
        assertEquals("tcp:8080", d.config().healthCheck().spec());
        assertEquals("alive", assertInstanceOf(Command.Deploy.class,
                CommandParser.parse("deploy a -- x")).config().healthCheck().spec());

        assertEquals(new Command.SetStrategy("api", "circuit-breaker:threshold=2"),
                CommandParser.parse("set-strategy api circuit-breaker:threshold=2"));
        assertInstanceOf(Command.Reconcile.class, CommandParser.parse("reconcile"));

        assertMessage("deploy a --strategy sometimes -- x", "unknown restart strategy 'sometimes'");
        assertMessage("deploy a --health http:80 -- x", "unknown health check");
        assertMessage("set-strategy api", "usage: set-strategy");
        assertMessage("set-strategy api backoff:speed=2", "unknown parameter 'speed'");
        assertMessage("reconcile now", "takes no arguments");
    }

    private static void assertMessage(String line, String expectedPart) {
        CommandParseException e = assertThrows(CommandParseException.class, () -> CommandParser.parse(line));
        assertTrue(e.getMessage().contains(expectedPart), "'" + line + "' gave: " + e.getMessage());
    }
}
