package com.containercraft.cli;

import com.containercraft.control.OrchestrationService;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Drives the shell with a script, exactly as a user would type it. */
class CLIApplicationTest {

    private Path dataDir;
    private OrchestrationService service;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = Files.createTempDirectory("cc-cli-test");
        service = OrchestrationService.create(dataDir);
    }

    @AfterEach
    void tearDown() throws Exception {
        service.close();
        TestFiles.deleteRecursively(dataDir);
    }

    /** Quotes each part so paths with spaces survive the shell's tokenizer. */
    private static String javaCmd(String... args) {
        StringBuilder sb = new StringBuilder();
        for (String part : JavaCommand.of(args)) {
            sb.append(" \"").append(part).append('"');
        }
        return sb.toString();
    }

    private String runScript(String script) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        new CLIApplication(service, new BufferedReader(new StringReader(script)), out, false).run();
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void scriptedSessionDeploysCrashesStopsAndReportsErrors() throws Exception {
        String out = runScript(String.join("\n",
                "# comment lines are ignored",
                "deploy svc --instances 2 --" + javaCmd("sleep", "60000"),
                "deploy crashy --strategy backoff:initial=100ms,attempts=1 --" + javaCmd("exit", "3", "100"),
                "sleep 2500",
                "list",
                "status crashy",
                "logs crashy --stderr",
                "stop svc",
                "status svc",
                "status ghost",
                "frobnicate",
                "exit",
                "list"));                                   // never reached

        assertContains(out, "deployed svc (2 instances)");
        assertContains(out, "[event] svc-1 PENDING -> STARTING (deploy)");
        assertContains(out, "[event] crashy-1 RUNNING -> FAILED (exit code 3");
        assertContains(out, "svc                  2/2       active");
        assertContains(out, "[event] crashy-1 FAILED -> BACKOFF (backoff attempt 1/1, delay 100ms)");
        assertContains(out, "[event] crashy-1 BACKOFF -> RESTARTING (restart by backoff)");
        assertContains(out, "[event] crashy-1 FAILED -> CRASH_LOOP (gave up after 1 restarts");
        assertContains(out, "crashy: 0/1 running, active");
        assertContains(out, "CRASH_LOOP");
        assertContains(out, "code 3");
        assertContains(out, "stopped svc (it will not be restarted automatically; use 'start')");
        assertContains(out, "svc: 0/2 running, stopped by user");
        assertContains(out, "error: no workload named 'ghost'");
        assertContains(out, "error: unknown command 'frobnicate' (type 'help')");
        assertTrue(out.indexOf("cc> list") == out.lastIndexOf("cc> list"), "commands after 'exit' must not run");
    }

    @Test
    void helpListsCommands() throws Exception {
        String out = runScript("help\n");
        assertContains(out, "deploy <name>");
        assertContains(out, "logs <name>");
    }

    @Test
    void byteOrderMarkFromWindowsPipeIsIgnored() throws Exception {
        // Windows PowerShell sends EF BB BF before piped text; Java decodes it as U+FEFF.
        String out = runScript("\uFEFFlist\n");
        assertContains(out, "no workloads deployed");
        assertTrue(!out.contains("unknown command"), out);
    }

    @Test
    void emptyListIsFriendly() throws Exception {
        assertContains(runScript("list\n"), "no workloads deployed");
    }

    private static void assertContains(String out, String expected) {
        assertTrue(out.contains(expected), "expected to find:\n  " + expected + "\nin output:\n" + out);
    }
}
