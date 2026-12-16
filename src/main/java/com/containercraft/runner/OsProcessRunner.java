package com.containercraft.runner;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.util.TimeProvider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Launches workloads as <b>real operating-system processes</b> using {@link ProcessBuilder}.
 *
 * <h2>Log capture</h2>
 * stdout and stderr are redirected <em>by the OS</em> straight into files
 * ({@code <logRoot>/<workload>/<instance>.out.log} and {@code .err.log}) using
 * {@link ProcessBuilder.Redirect#appendTo}. We deliberately do <em>not</em> read the output through
 * Java pipes: a pipe has a small OS buffer, and if nobody drains it fast enough the child process
 * blocks forever on its next write. File redirection needs no reader thread at all.
 *
 * <h2>stdin</h2>
 * The child's stdin is closed immediately, so a program that reads input gets end-of-file instead
 * of hanging forever waiting for a keyboard that does not exist.
 *
 * <h2>Threads</h2>
 * One single-threaded daemon executor delivers exit notifications. Single-threaded means exit
 * notifications are handled one at a time, in order, which keeps later event recording simple.
 *
 * <h2>Safety</h2>
 * This class only ever signals processes it started itself (tracked in {@code live}). It has no
 * method that accepts an arbitrary PID.
 */
public final class OsProcessRunner implements WorkloadRunner {

    private final Path logRoot;
    private final TimeProvider time;
    private final ExecutorService callbackPool;
    private final Executor callbackExecutor;
    private final Set<OsRunHandle> live = ConcurrentHashMap.newKeySet();
    private final Map<OsRunHandle, Duration> graceByHandle = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public OsProcessRunner(Path logRoot, TimeProvider time) {
        this.logRoot = Objects.requireNonNull(logRoot, "logRoot");
        this.time = Objects.requireNonNull(time, "time");
        this.callbackPool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "cc-process-exit");
            t.setDaemon(true);
            return t;
        });
        // If the pool has been shut down, run the callback inline rather than lose an exit event.
        this.callbackExecutor = task -> {
            try {
                callbackPool.execute(task);
            } catch (RejectedExecutionException e) {
                task.run();
            }
        };
    }

    @Override
    public RunnerKind kind() {
        return RunnerKind.OS_PROCESS;
    }

    @Override
    public RunHandle start(WorkloadConfig config, String instanceId) throws LaunchException {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(instanceId, "instanceId");
        if (closed.get()) {
            throw new IllegalStateException("runner is closed");
        }

        Path workDir = config.workingDirectory().orElse(null);
        if (workDir != null && !Files.isDirectory(workDir)) {
            throw new LaunchException("working directory does not exist: " + workDir);
        }

        Path logDir = logRoot.resolve(config.name());
        Path out = logDir.resolve(instanceId + ".out.log");
        Path err = logDir.resolve(instanceId + ".err.log");
        try {
            Files.createDirectories(logDir);
        } catch (IOException e) {
            throw new LaunchException("cannot create log directory " + logDir, e);
        }

        ProcessBuilder pb = new ProcessBuilder(config.command());
        if (workDir != null) {
            pb.directory(workDir.toFile());
        }
        pb.environment().putAll(config.environment());
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(out.toFile()));
        pb.redirectError(ProcessBuilder.Redirect.appendTo(err.toFile()));

        Instant startedAt = time.now();
        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            throw new LaunchException("failed to launch " + config.command() + ": " + e.getMessage(), e);
        }
        try {
            process.getOutputStream().close();   // child sees EOF on stdin
        } catch (IOException ignored) {
            // harmless: the child may already have exited
        }

        OsRunHandle handle = new OsRunHandle(instanceId, config.name(), process, startedAt,
                out, err, time, callbackExecutor, this::forget);
        if (process.isAlive()) {
            live.add(handle);
            graceByHandle.put(handle, config.stopGracePeriod());
            // Re-check: the process may have died between isAlive() and add(); forget() is idempotent.
            if (!process.isAlive()) {
                handle.onExit().thenRun(() -> forget(handle));
            }
        }
        return handle;
    }

    private void forget(OsRunHandle handle) {
        live.remove(handle);
        graceByHandle.remove(handle);
    }

    /** Number of processes started by this runner that are still being tracked as alive. */
    public int liveCount() {
        return live.size();
    }

    /**
     * Stops every process this runner launched. All processes are signalled first and then
     * waited on, so N processes take about one grace period in total, not N grace periods.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<OsRunHandle> handles = new ArrayList<>(live);
        List<List<ProcessHandle>> descendants = new ArrayList<>();
        for (OsRunHandle h : handles) {
            descendants.add(h.beginStop());
        }
        try {
            for (int i = 0; i < handles.size(); i++) {
                OsRunHandle h = handles.get(i);
                Duration grace = graceByHandle.getOrDefault(h, WorkloadConfig.DEFAULT_STOP_GRACE);
                h.finishStop(descendants.get(i), grace);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            handles.forEach(h -> h.snapshot().ifPresent(s ->
                    ProcessHandle.of(s.pid()).ifPresent(ProcessHandle::destroyForcibly)));
        }
        callbackPool.shutdown();
        try {
            callbackPool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
