package com.containercraft.simulation;

import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.model.WorkerNode;
import com.containercraft.runner.ExitInfo;
import com.containercraft.runner.LaunchException;
import com.containercraft.runner.ProcessSnapshot;
import com.containercraft.runner.RunHandle;
import com.containercraft.runner.RunnerKind;
import com.containercraft.runner.WorkloadRunner;
import com.containercraft.util.TaskScheduler;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.random.RandomGenerator;

/**
 * A {@link WorkloadRunner} that starts <b>virtual</b> workloads instead of OS processes
 * (spec Module B, SimulatedRunner).
 *
 * <p>It implements the same interface as {@code OsProcessRunner}, so the ProcessManager,
 * RecoveryManager and ReconciliationEngine drive it exactly as they drive real processes
 * (polymorphism). What differs is honest: handles report {@link RunnerKind#SIMULATED}, no PID, no
 * OS snapshot and no log files.
 *
 * <h2>What {@link #start} does</h2>
 * <ol>
 *   <li>Asks the {@link Cluster} (and so the {@link com.containercraft.scheduler.Scheduler}) for a
 *       node with room for the workload's CPU/memory request. If there is none it throws
 *       {@link LaunchException}, which the recovery code already treats as a failed start.</li>
 *   <li>Reads the workload's {@link SimulatedWorkload} behaviour and draws, with a generator seeded
 *       for this one run, when the run will crash or finish.</li>
 *   <li>Puts that exit as one event in the {@link SimulationEngine}. No thread per workload.</li>
 * </ol>
 * When the run ends (by itself, by {@link Handle#stop}, {@link Handle#kill} or
 * {@link Handle#fail}) its node resources are released first, then the exit future completes.
 *
 * <h2>Repeatable randomness</h2>
 * The generator for a run is seeded from (simulation seed, instance id, run number). So "run 3 of
 * {@code api-2}" always gets the same draws, even if a different restart strategy makes runs
 * happen at different times or in a different order. That keeps strategy comparisons fair.
 *
 * <p>Single-threaded, like the engine it uses.
 */
public final class SimulatedRunner implements WorkloadRunner {

    private final SimulationEngine engine;
    private final Cluster cluster;
    private final long seed;
    private final Map<String, SimulatedWorkload> behaviours = new HashMap<>();
    private final Map<String, SimulatedWorkload> instanceBehaviours = new HashMap<>();
    private final Map<String, Integer> runCounts = new HashMap<>();
    private final Map<String, Handle> live = new LinkedHashMap<>();
    private final Map<String, Duration> extraStartup = new HashMap<>();
    private SimulatedWorkload defaultBehaviour = SimulatedWorkload.STABLE;
    private boolean closed;

    public SimulatedRunner(SimulationEngine engine, Cluster cluster, long seed) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.cluster = Objects.requireNonNull(cluster, "cluster");
        this.seed = seed;
    }

    /** Sets how instances of {@code workloadName} behave. Takes effect from their next run. */
    public void define(String workloadName, SimulatedWorkload behaviour) {
        behaviours.put(Objects.requireNonNull(workloadName), Objects.requireNonNull(behaviour));
    }

    /**
     * Sets how one instance behaves, overriding its workload's behaviour (Phase 6 replay: only the
     * instances that failed in the recorded incident get the fault).
     */
    public void defineInstance(String instanceId, SimulatedWorkload behaviour) {
        instanceBehaviours.put(Objects.requireNonNull(instanceId), Objects.requireNonNull(behaviour));
    }

    /** Behaviour for workloads that were not {@link #define defined}. Default: stable service. */
    public void setDefaultBehaviour(SimulatedWorkload behaviour) {
        this.defaultBehaviour = Objects.requireNonNull(behaviour);
    }

    public SimulatedWorkload behaviourOf(String workloadName) {
        return behaviours.getOrDefault(workloadName, defaultBehaviour);
    }

    /**
     * Chaos hook (StartupDelay, Phase 5): runs of {@code workloadName} started from now on need
     * {@code extra} more time to become ready. {@code Duration.ZERO} removes the delay.
     */
    public void setExtraStartup(String workloadName, Duration extra) {
        if (extra.isNegative()) {
            throw new IllegalArgumentException("extra startup must be >= 0");
        }
        if (extra.isZero()) {
            extraStartup.remove(workloadName);
        } else {
            extraStartup.put(workloadName, extra);
        }
    }

    public Cluster cluster() {
        return cluster;
    }

    @Override
    public RunnerKind kind() {
        return RunnerKind.SIMULATED;
    }

    @Override
    public RunHandle start(WorkloadConfig config, String instanceId) throws LaunchException {
        if (closed) {
            throw new LaunchException("simulated runner is closed");
        }
        if (live.containsKey(instanceId)) {
            throw new LaunchException(instanceId + " is already running");
        }
        ResourceConfig req = config.resources();
        WorkerNode node = cluster.place(instanceId, req).orElseThrow(() -> new LaunchException(
                "no node can fit " + instanceId + " (cpu " + req.cpuMillicores() + "m, mem " + req.memoryMb()
                        + "MB, scheduler " + cluster.scheduler().name() + ")"));

        SimulatedWorkload b = instanceBehaviours.getOrDefault(instanceId, behaviourOf(config.name()));
        int run = runCounts.merge(instanceId, 1, Integer::sum);
        RandomGenerator rng = new SplittableRandom(runSeed(seed, instanceId, run));

        VirtualClock clock = engine.clock();
        Instant startedAt = clock.now();
        Duration startup = b.startupTime().plus(extraStartup.getOrDefault(config.name(), Duration.ZERO));
        Instant readyAt = startedAt.plus(startup);
        Optional<Duration> ttf = b.failure().timeToFailure(Duration.between(clock.start(), readyAt), rng);

        // Whichever comes first ends the run: a crash, or (for a job) finishing normally.
        Duration afterReady = null;
        int code = 0;
        if (ttf.isPresent()) {
            afterReady = ttf.get();
            code = b.failureExitCode();
        }
        if (b.runtime().isPresent() && (afterReady == null || b.runtime().get().compareTo(afterReady) < 0)) {
            afterReady = b.runtime().get();
            code = 0;
        }

        Handle h = new Handle(instanceId, config.name(), startedAt, readyAt, node, run);
        live.put(instanceId, h);
        if (afterReady != null) {
            int exitCode = code;
            Duration total = startup.plus(afterReady);
            h.plannedExitAt = startedAt.plus(total);
            h.exitEvent = engine.schedule(total, () -> h.end(exitCode, false));
        }
        return h;
    }

    /** Mixes the three parts into one seed. Same inputs give the same seed on every JVM. */
    static long runSeed(long seed, String instanceId, int run) {
        long h = seed * 0x9E3779B97F4A7C15L;
        h = (h ^ instanceId.hashCode()) * 0xBF58476D1CE4E5B9L;
        h = (h ^ run) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    /** The live run of an instance, if any. Phase 5 chaos uses this to fail a chosen instance. */
    public Optional<Handle> handle(String instanceId) {
        return Optional.ofNullable(live.get(instanceId));
    }

    public int liveCount() {
        return live.size();
    }

    /** Ends every live run as a requested stop, and refuses new starts. Idempotent. */
    @Override
    public void close() {
        closed = true;
        for (Handle h : new ArrayList<>(live.values())) {
            h.end(0, true);
        }
    }

    /** One virtual run. All methods run on the simulation thread. */
    public final class Handle implements RunHandle {
        private final String instanceId;
        private final String workload;
        private final Instant startedAt;
        private final Instant readyAt;
        private final WorkerNode node;
        private final int runNumber;
        private final CompletableFuture<ExitInfo> exit = new CompletableFuture<>();
        private TaskScheduler.Cancellable exitEvent = TaskScheduler.Cancellable.NONE;
        private Instant plannedExitAt;

        Handle(String instanceId, String workload, Instant startedAt, Instant readyAt, WorkerNode node, int runNumber) {
            this.instanceId = instanceId;
            this.workload = workload;
            this.startedAt = startedAt;
            this.readyAt = readyAt;
            this.node = node;
            this.runNumber = runNumber;
        }

        /**
         * Ends the run. Idempotent: a second call returns the first result. Order matters: the
         * planned exit event is cancelled and the node resources are freed <em>before</em> the exit
         * future completes, because completing it runs the ProcessManager callback right away.
         */
        ExitInfo end(int exitCode, boolean stopRequested) {
            if (exit.isDone()) {
                return exit.join();
            }
            exitEvent.cancel();
            cluster.release(instanceId);
            live.remove(instanceId);
            exit.complete(new ExitInfo(instanceId, -1, exitCode, stopRequested, startedAt, engine.clock().now()));
            return exit.join();
        }

        /** Chaos hook: the program crashes now with {@code exitCode} (not a requested stop). */
        public void fail(int exitCode) {
            end(exitCode, false);
        }

        /** The node this run was placed on. */
        public WorkerNode node()               { return node; }
        /** 1 for the first run of this instance id, 2 for the next, ... */
        public int runNumber()                 { return runNumber; }
        @Override public Instant readyAt()     { return readyAt; }
        /** True once the startup time has passed and the run is still alive. */
        public boolean isReady()               { return isAlive() && !engine.clock().now().isBefore(readyAt); }
        /** When the run will end by itself, if the model says it will. */
        public Optional<Instant> plannedExitAt() { return Optional.ofNullable(plannedExitAt); }

        @Override public String instanceId()   { return instanceId; }
        @Override public String workloadName() { return workload; }
        @Override public RunnerKind kind()     { return RunnerKind.SIMULATED; }
        @Override public OptionalLong pid()    { return OptionalLong.empty(); }
        @Override public Instant startedAt()   { return startedAt; }
        @Override public boolean isAlive()     { return !exit.isDone(); }

        @Override
        public CompletableFuture<ExitInfo> onExit() {
            return exit.copy();
        }

        /** A simulated stop is immediate; the grace period is not modelled. */
        @Override
        public ExitInfo stop(Duration gracePeriod) {
            return end(0, true);
        }

        /** Abrupt end, counted as a failure (exit code 137, like SIGKILL on Linux). */
        @Override
        public void kill() {
            end(137, false);
        }

        @Override public Optional<ProcessSnapshot> snapshot() { return Optional.empty(); }
        @Override public Optional<Path> stdoutLog()           { return Optional.empty(); }
        @Override public Optional<Path> stderrLog()           { return Optional.empty(); }
    }
}
