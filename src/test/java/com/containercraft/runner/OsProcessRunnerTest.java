package com.containercraft.runner;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.LogTail;
import com.containercraft.util.TestFiles;
import com.containercraft.util.TimeProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests: every test launches <b>real OS processes</b> (a small Java program).
 * Each waits with a timeout so a bug produces a failure, not a hung build.
 */
class OsProcessRunnerTest {

    private static final long TIMEOUT_S = 20;

    private Path logRoot;
    private OsProcessRunner runner;

    @BeforeEach
    void setUp() throws Exception {
        logRoot = Files.createTempDirectory("cc-runner-test");
        runner = new OsProcessRunner(logRoot, TimeProvider.system());
    }

    @AfterEach
    void tearDown() throws Exception {
        runner.close();                     // also proves close() kills leftovers
        TestFiles.deleteRecursively(logRoot);
    }

    private static WorkloadConfig config(String name, String... appArgs) {
        return WorkloadConfig.builder(name).command(JavaCommand.of(appArgs)).build();
    }

    @Test
    void startsRealProcessAndReportsPid() throws Exception {
        RunHandle h = runner.start(config("sleeper", "sleep", "30000"), "sleeper-1");

        assertEquals(RunnerKind.OS_PROCESS, h.kind());
        assertTrue(h.pid().isPresent());
        assertTrue(h.pid().getAsLong() > 0);
        assertTrue(h.isAlive());
        // The PID really exists in the operating system:
        assertTrue(ProcessHandle.of(h.pid().getAsLong()).map(ProcessHandle::isAlive).orElse(false));
        ProcessSnapshot snap = h.snapshot().orElseThrow();
        assertEquals(h.pid().getAsLong(), snap.pid());
        assertTrue(snap.alive());
        assertEquals(1, runner.liveCount());
    }

    @Test
    void capturesStdoutAndStderrIntoSeparateFiles() throws Exception {
        RunHandle h = runner.start(config("echoer", "echo"), "echoer-1");
        h.onExit().get(TIMEOUT_S, TimeUnit.SECONDS);

        Path out = h.stdoutLog().orElseThrow();
        Path err = h.stderrLog().orElseThrow();
        assertEquals(logRoot.resolve("echoer").resolve("echoer-1.out.log"), out);
        assertEquals(List.of("hello-stdout"), LogTail.lastLines(out, 10));
        // contains(), not equals(): if JAVA_TOOL_OPTIONS is set on the machine, the child JVM
        // also prints "Picked up JAVA_TOOL_OPTIONS ..." to stderr — which we capture faithfully.
        List<String> errLines = LogTail.lastLines(err, 10);
        assertTrue(errLines.contains("hello-stderr"), "stderr was " + errLines);
        assertFalse(errLines.contains("hello-stdout"), "stdout leaked into stderr");
    }

    @Test
    void detectsNormalExit() throws Exception {
        RunHandle h = runner.start(config("ok", "exit", "0"), "ok-1");
        ExitInfo exit = h.onExit().get(TIMEOUT_S, TimeUnit.SECONDS);

        assertEquals(0, exit.exitCode());
        assertFalse(exit.stopRequested());
        assertTrue(exit.isUnexpected());     // nobody asked it to stop
        assertFalse(exit.isFailure());       // ...but it did not fail
        assertEquals("ok-1", exit.instanceId());
        assertFalse(h.isAlive());
    }

    @Test
    void detectsCrashWithFailureExitCode() throws Exception {
        RunHandle h = runner.start(config("crasher", "exit", "3", "200"), "crasher-1");
        ExitInfo exit = h.onExit().get(TIMEOUT_S, TimeUnit.SECONDS);

        assertEquals(3, exit.exitCode());
        assertTrue(exit.isFailure());
        assertFalse(exit.stopRequested());
        assertTrue(exit.uptime().toMillis() >= 150, "uptime was " + exit.uptime());
    }

    @Test
    void deliberateStopIsNotReportedAsCrash() throws Exception {
        RunHandle h = runner.start(config("sleeper", "sleep", "60000"), "sleeper-1");
        waitForLine(h.stdoutLog().orElseThrow(), "ready");

        ExitInfo exit = h.stop(Duration.ofSeconds(5));

        assertFalse(h.isAlive());
        assertTrue(exit.stopRequested());
        assertFalse(exit.isFailure(), "a requested stop must never count as a failure");
        assertFalse(exit.isUnexpected());
        // The future seen by other listeners carries the same verdict:
        assertTrue(h.onExit().get(TIMEOUT_S, TimeUnit.SECONDS).stopRequested());
        assertEquals(0, runner.liveCount());
    }

    @Test
    void stopIsIdempotentAndSafeAfterExit() throws Exception {
        RunHandle h = runner.start(config("ok", "exit", "0"), "ok-1");
        ExitInfo first = h.onExit().get(TIMEOUT_S, TimeUnit.SECONDS);

        ExitInfo again = h.stop(Duration.ofSeconds(1));   // already dead: just returns the info
        assertEquals(first, again);
        assertFalse(again.stopRequested());
    }

    @Test
    void stopAlsoTerminatesChildProcesses() throws Exception {
        RunHandle h = runner.start(config("parent", "spawn-child", "60000"), "parent-1");
        String line = waitForLine(h.stdoutLog().orElseThrow(), "child=");
        long childPid = Long.parseLong(line.substring("child=".length()).trim());
        assertTrue(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false));

        h.stop(Duration.ofSeconds(5));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_S);
        while (ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false)
                && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertFalse(ProcessHandle.of(childPid).map(ProcessHandle::isAlive).orElse(false),
                "grandchild process should have been terminated");
    }

    @Test
    void passesEnvironmentVariables() throws Exception {
        WorkloadConfig c = WorkloadConfig.builder("envy").command(JavaCommand.of("env", "CC_GREETING"))
                .env("CC_GREETING", "namaste").build();
        RunHandle h = runner.start(c, "envy-1");
        h.onExit().get(TIMEOUT_S, TimeUnit.SECONDS);

        assertEquals(List.of("namaste"), LogTail.lastLines(h.stdoutLog().orElseThrow(), 1));
    }

    @Test
    void missingExecutableThrowsLaunchException() {
        WorkloadConfig c = WorkloadConfig.builder("ghost").command("definitely-not-a-real-binary-cc").build();
        assertThrows(LaunchException.class, () -> runner.start(c, "ghost-1"));
    }

    @Test
    void missingWorkingDirectoryThrowsLaunchException() {
        WorkloadConfig c = WorkloadConfig.builder("lost").command(JavaCommand.of("exit", "0"))
                .workingDirectory(logRoot.resolve("does-not-exist")).build();
        assertThrows(LaunchException.class, () -> runner.start(c, "lost-1"));
    }

    @Test
    void closeStopsAllRunningProcesses() throws Exception {
        RunHandle a = runner.start(config("multi", "sleep", "60000"), "multi-1");
        RunHandle b = runner.start(config("multi", "sleep", "60000"), "multi-2");
        assertEquals(2, runner.liveCount());

        runner.close();

        assertFalse(a.isAlive());
        assertFalse(b.isAlive());
        assertTrue(a.onExit().get(TIMEOUT_S, TimeUnit.SECONDS).stopRequested());
        assertTrue(b.onExit().get(TIMEOUT_S, TimeUnit.SECONDS).stopRequested());
        assertThrows(IllegalStateException.class, () -> runner.start(config("late", "exit", "0"), "late-1"));
    }

    @Test
    void onExitFutureCannotBeCompletedByCallers() throws Exception {
        RunHandle h = runner.start(config("sleeper", "sleep", "30000"), "sleeper-1");
        h.onExit().complete(null);           // completes only the defensive copy

        assertFalse(h.onExit().isDone());
        assertTrue(h.isAlive());
    }

    /** Polls a log file until a line starting with {@code prefix} appears (JVM startup takes time). */
    private static String waitForLine(Path log, String prefix) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_S);
        while (System.nanoTime() < deadline) {
            for (String line : LogTail.lastLines(log, 20)) {
                if (line.startsWith(prefix)) {
                    return line;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("timed out waiting for '" + prefix + "' in " + log);
    }
}
