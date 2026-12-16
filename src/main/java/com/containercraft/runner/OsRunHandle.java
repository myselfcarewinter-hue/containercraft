package com.containercraft.runner;

import com.containercraft.model.ProcessIdentity;
import com.containercraft.util.TimeProvider;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * {@link RunHandle} for a real OS process. Package-private: outside code only sees the interface.
 *
 * <h2>Concurrency design</h2>
 * Three kinds of threads touch this object:
 * <ol>
 *   <li>The caller of {@link #stop} (CLI / ProcessManager thread).</li>
 *   <li>The JDK's internal process-reaper thread, which completes {@link Process#onExit()}.</li>
 *   <li>The runner's exit-callback executor, which builds the {@link ExitInfo}.</li>
 * </ol>
 * Shared mutable state is limited to {@code stopRequested} (an {@link AtomicBoolean}) and the
 * {@code exitFuture} (a {@link CompletableFuture}, which is thread-safe and completes only once).
 * {@code stop()} sets the flag <em>before</em> signalling the process, so by the time the exit
 * callback reads it, the write is guaranteed visible. That ordering is what prevents a deliberate
 * stop from being reported as a crash.
 */
final class OsRunHandle implements RunHandle {

    private final String instanceId;
    private final String workloadName;
    private final Process process;
    private final ProcessIdentity identity;
    private final Instant startedAt;
    private final Path stdoutLog;
    private final Path stderrLog;
    private final TimeProvider time;

    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final CompletableFuture<ExitInfo> exitFuture = new CompletableFuture<>();

    OsRunHandle(String instanceId, String workloadName, Process process, Instant startedAt,
                Path stdoutLog, Path stderrLog, TimeProvider time,
                Executor callbackExecutor, Consumer<OsRunHandle> onTerminated) {
        this.instanceId = instanceId;
        this.workloadName = workloadName;
        this.process = process;
        this.identity = ProcessIdentity.of(process.toHandle());
        this.startedAt = startedAt;
        this.stdoutLog = stdoutLog;
        this.stderrLog = stderrLog;
        this.time = time;

        // Termination detection: no polling, no thread per process. The JDK notifies us.
        process.onExit().whenCompleteAsync((p, error) -> {
            int code = (error == null) ? process.exitValue() : -1;
            ExitInfo info = new ExitInfo(instanceId, process.pid(), code,
                    stopRequested.get(), startedAt, time.now());
            onTerminated.accept(this);
            exitFuture.complete(info);
        }, callbackExecutor);
    }

    ProcessIdentity identity() {
        return identity;
    }

    @Override public String instanceId()     { return instanceId; }
    @Override public String workloadName()   { return workloadName; }
    @Override public RunnerKind kind()       { return RunnerKind.OS_PROCESS; }
    @Override public OptionalLong pid()      { return OptionalLong.of(process.pid()); }
    @Override public Instant startedAt()     { return startedAt; }
    @Override public boolean isAlive()       { return process.isAlive(); }
    @Override public Optional<Path> stdoutLog() { return Optional.of(stdoutLog); }
    @Override public Optional<Path> stderrLog() { return Optional.of(stderrLog); }

    @Override
    public CompletableFuture<ExitInfo> onExit() {
        return exitFuture.copy();
    }

    @Override
    public Optional<ProcessSnapshot> snapshot() {
        return Optional.of(ProcessSnapshot.of(process.toHandle()));
    }

    /**
     * Phase one of stopping: mark the stop as requested and send a polite termination signal
     * to the process and its descendants. Returns the descendants seen, so they can be forced later.
     */
    List<ProcessHandle> beginStop() {
        stopRequested.set(true);                       // MUST happen before destroy()
        // Snapshot children first: once the parent dies they are re-parented and we lose track.
        List<ProcessHandle> descendants = process.descendants().toList();
        process.destroy();                             // SIGTERM on Unix; forceful on Windows
        descendants.forEach(ProcessHandle::destroy);
        return descendants;
    }

    /** Phase two: wait up to {@code grace}; force-kill anything still alive. */
    void finishStop(List<ProcessHandle> descendants, Duration grace) throws InterruptedException {
        boolean exited = process.waitFor(Math.max(0, grace.toMillis()), TimeUnit.MILLISECONDS);
        if (!exited) {
            process.destroyForcibly();                 // SIGKILL on Unix
        }
        descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        process.waitFor();
    }

    @Override
    public void kill() {
        // stopRequested is deliberately NOT set: this exit must be seen as a failure.
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    @Override
    public ExitInfo stop(Duration gracePeriod) throws InterruptedException {
        if (process.isAlive()) {
            List<ProcessHandle> descendants = beginStop();
            finishStop(descendants, gracePeriod);
        }
        try {
            return exitFuture.get();
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("exit callback failed for " + instanceId, e.getCause());
        }
    }

    @Override
    public String toString() {
        return "OsRunHandle{" + instanceId + ", pid=" + process.pid() + ", alive=" + process.isAlive() + "}";
    }
}
