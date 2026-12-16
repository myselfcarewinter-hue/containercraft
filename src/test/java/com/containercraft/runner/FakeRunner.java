package com.containercraft.runner;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.util.TimeProvider;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;

/**
 * Test double for {@link WorkloadRunner}: starts nothing, hands out {@link Handle}s that the test
 * ends with {@link Handle#crash} or {@link Handle#finish}. Exit callbacks then run synchronously
 * on the test thread, which makes recovery tests deterministic.
 */
public final class FakeRunner implements WorkloadRunner {

    private final TimeProvider time;
    private final List<Handle> started = new ArrayList<>();
    private int failNextLaunches;

    public FakeRunner(TimeProvider time) {
        this.time = time;
    }

    /** The next {@code n} launches throw a {@link LaunchException}. */
    public void failNextLaunches(int n) {
        this.failNextLaunches = n;
    }

    public List<Handle> started() {
        return started;
    }

    public Handle last() {
        return started.get(started.size() - 1);
    }

    @Override
    public RunnerKind kind() {
        return RunnerKind.SIMULATED;
    }

    @Override
    public RunHandle start(WorkloadConfig config, String instanceId) throws LaunchException {
        if (failNextLaunches > 0) {
            failNextLaunches--;
            throw new LaunchException("fake launch failure");
        }
        Handle h = new Handle(instanceId, config.name(), time.now());
        started.add(h);
        return h;
    }

    @Override
    public void close() {
    }

    /** One fake run. */
    public final class Handle implements RunHandle {
        private final String instanceId;
        private final String workload;
        private final Instant startedAt;
        private final CompletableFuture<ExitInfo> exit = new CompletableFuture<>();
        private boolean killed;

        Handle(String instanceId, String workload, Instant startedAt) {
            this.instanceId = instanceId;
            this.workload = workload;
            this.startedAt = startedAt;
        }

        /** The program ends by itself with this exit code (a crash if non-zero). */
        public void crash(int code) {
            exit.complete(new ExitInfo(instanceId, -1, code, false, startedAt, time.now()));
        }

        public void finish() {
            crash(0);
        }

        public boolean killed() {
            return killed;
        }

        @Override public String instanceId()   { return instanceId; }
        @Override public String workloadName() { return workload; }
        @Override public RunnerKind kind()     { return RunnerKind.SIMULATED; }
        @Override public OptionalLong pid()    { return OptionalLong.empty(); }
        @Override public Instant startedAt()   { return startedAt; }
        @Override public boolean isAlive()     { return !exit.isDone(); }
        @Override public CompletableFuture<ExitInfo> onExit() { return exit; }

        @Override
        public ExitInfo stop(Duration gracePeriod) {
            exit.complete(new ExitInfo(instanceId, -1, 0, true, startedAt, time.now()));
            return exit.join();
        }

        @Override
        public void kill() {
            killed = true;
            exit.complete(new ExitInfo(instanceId, -1, 137, false, startedAt, time.now()));
        }

        @Override public Optional<ProcessSnapshot> snapshot() { return Optional.empty(); }
        @Override public Optional<Path> stdoutLog() { return Optional.empty(); }
        @Override public Optional<Path> stderrLog() { return Optional.empty(); }
    }
}
