package com.containercraft.simulation;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.control.OrchestrationService;
import com.containercraft.control.ReconciliationEngine;
import com.containercraft.evaluation.MetricsCollector;
import com.containercraft.events.EventListener;
import com.containercraft.events.EventPublisher;
import com.containercraft.events.EventType;
import com.containercraft.events.InMemoryEventStore;
import com.containercraft.events.LifecycleEventBridge;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.InstanceView;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.WorkerNode;
import com.containercraft.model.Workload;
import com.containercraft.process.ProcessManager;
import com.containercraft.process.ProcessRegistry;
import com.containercraft.recovery.RecoveryManager;
import com.containercraft.scheduler.SchedulerFactory;
import com.containercraft.util.IdGenerator;
import com.containercraft.util.TaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One complete simulated environment, ready to run (Facade pattern: one object hides the wiring).
 *
 * <p>The key design point: the simulation uses the <b>same</b> Phase 2-3 classes as real mode.
 * <pre>
 *   real mode:  ProcessManager(OsProcessRunner, system clock)   + RecoveryManager(RealTaskScheduler)
 *   simulation: ProcessManager(SimulatedRunner, VirtualClock)   + RecoveryManager(SimulationEngine)
 * </pre>
 * Only the three "seams" are swapped: the runner ({@code WorkloadRunner}), the clock
 * ({@code TimeProvider}) and the timer ({@code TaskScheduler}). Restart strategies, the lifecycle
 * state machine and reconciliation run unchanged, so what the simulator shows is what the real
 * supervisor would decide under the same failures.
 *
 * <p>What it adds: worker nodes with a {@link com.containercraft.scheduler.Scheduler}, a timeline of
 * every lifecycle change (in virtual time) and a {@link SimulationSummary}.
 *
 * <p>Single-threaded: create it, deploy, and {@link #runFor run} on the same thread. There is no
 * health monitoring in the simulation: a simulated crash is seen at once through the exit event.
 */
public final class Simulation implements AutoCloseable {

    /** Fixed start time, so timelines from two runs can be compared line by line. */
    public static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    /**
     * @param seed              seed for all failure-model randomness
     * @param nodes             node templates; the simulation works on empty copies of them
     * @param scheduler         scheduler name, see {@link SchedulerFactory#NAMES}
     * @param reconcileInterval how often the reconciliation loop runs (virtual time)
     * @param timelineLimit     how many timeline entries to keep (later ones are only counted)
     * @param metrics           stability and recovery windows for the MetricsCollector (Phase 5)
     * @param nodeSampleInterval how often node loads are sampled for the metrics (Phase 5)
     */
    public record Settings(long seed, List<WorkerNode> nodes, String scheduler,
                           Duration reconcileInterval, int timelineLimit,
                           MetricsCollector.Settings metrics, Duration nodeSampleInterval) {

        public Settings {
            nodes = List.copyOf(nodes);
            SchedulerFactory.create(scheduler);                // fail early on an unknown name
            if (reconcileInterval == null || reconcileInterval.isZero() || reconcileInterval.isNegative()) {
                throw new IllegalArgumentException("reconcileInterval must be > 0");
            }
            if (timelineLimit < 0) {
                throw new IllegalArgumentException("timelineLimit must be >= 0");
            }
            Objects.requireNonNull(metrics, "metrics");
            if (nodeSampleInterval == null || nodeSampleInterval.isZero() || nodeSampleInterval.isNegative()) {
                throw new IllegalArgumentException("nodeSampleInterval must be > 0");
            }
        }

        /** 4 nodes (2 large, 2 small), least-loaded, reconcile every 5 s, seed 42, sample nodes every 1 s. */
        public static Settings defaults() {
            return new Settings(42, defaultNodes(4), "least-loaded", Duration.ofSeconds(5), 100_000,
                    MetricsCollector.Settings.DEFAULT, Duration.ofSeconds(1));
        }

        public Settings withSeed(long s) {
            return new Settings(s, nodes, scheduler, reconcileInterval, timelineLimit, metrics, nodeSampleInterval);
        }

        public Settings withNodes(List<WorkerNode> n) {
            return new Settings(seed, n, scheduler, reconcileInterval, timelineLimit, metrics, nodeSampleInterval);
        }

        public Settings withScheduler(String s) {
            return new Settings(seed, nodes, s, reconcileInterval, timelineLimit, metrics, nodeSampleInterval);
        }

        public Settings withTimelineLimit(int l) {
            return new Settings(seed, nodes, scheduler, reconcileInterval, l, metrics, nodeSampleInterval);
        }

        public Settings withMetrics(MetricsCollector.Settings m) {
            return new Settings(seed, nodes, scheduler, reconcileInterval, timelineLimit, m, nodeSampleInterval);
        }
    }

    /**
     * {@code count} nodes named node-1, node-2, ...; odd ones are large (4000m CPU, 8192 MB),
     * even ones small (2000m, 4096 MB). Simulated capacities, not real hardware.
     */
    public static List<WorkerNode> defaultNodes(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("need at least one node");
        }
        List<WorkerNode> nodes = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            boolean large = i % 2 == 1;
            nodes.add(new WorkerNode("node-" + i, large ? 4000 : 2000, large ? 8192 : 4096));
        }
        return nodes;
    }

    /** One lifecycle change, at a virtual time measured from {@link #START}. */
    public record TimelineEntry(Duration at, String instanceId, LifecycleState from, LifecycleState to,
                                String reason, String node) {
    }

    private final Settings settings;
    private final VirtualClock clock;
    private final SimulationEngine engine;
    private final Cluster cluster;
    private final SimulatedRunner runner;
    private final ProcessRegistry registry = new ProcessRegistry();
    private final ProcessManager pm;
    private final TaskScheduler.Cancellable reconcileLoop;
    private final TaskScheduler.Cancellable sampleLoop;
    private final MetricsCollector metrics;
    private final EventPublisher publisher = new EventPublisher();     // Phase 6
    private final InMemoryEventStore events = new InMemoryEventStore();
    private final LifecycleEventBridge bridge;
    private long nextEventId;
    private final List<TimelineEntry> timeline = new ArrayList<>();
    private final Map<LifecycleState, Long> transitionsInto = new EnumMap<>(LifecycleState.class);
    private long droppedTimelineEntries;
    private long realNanos;

    public Simulation(Settings settings) {
        this.settings = Objects.requireNonNull(settings);
        this.clock = new VirtualClock(START);
        this.engine = new SimulationEngine(clock);
        this.cluster = new Cluster(settings.nodes().stream().map(WorkerNode::emptyCopy).toList(),
                SchedulerFactory.create(settings.scheduler()));
        this.runner = new SimulatedRunner(engine, cluster, settings.seed());
        this.pm = new ProcessManager(runner, clock, new IdGenerator());
        RecoveryManager recovery = new RecoveryManager(registry, pm, engine);
        pm.addListener(recovery);
        pm.addListener(this::record);
        this.metrics = new MetricsCollector(clock, settings.metrics());
        pm.addListener(metrics);
        publisher.subscribe(events);
        // Event ids are a counter, not random UUIDs, so the same simulation gives the same events.
        this.bridge = new LifecycleEventBridge(publisher, () -> "sim-" + (++nextEventId),
                id -> cluster.nodeOf(id).map(WorkerNode::id).orElse(null));
        pm.addListener(bridge);
        this.reconcileLoop = new ReconciliationEngine(registry, pm).start(engine, settings.reconcileInterval());
        this.sampleLoop = engine.scheduleRepeating(settings.nodeSampleInterval(),
                () -> metrics.sampleNodes(cluster.nodes()));
    }

    /**
     * Registers a workload with its simulated behaviour and starts {@code desiredInstances}
     * instances now (same steps as a real {@code deploy}).
     *
     * @throws IllegalArgumentException if the name is taken or the restart strategy is invalid
     */
    public void deploy(WorkloadConfig config, SimulatedWorkload behaviour) {
        OrchestrationService.validate(config);
        runner.define(config.name(), behaviour);
        Workload w = new Workload(config);
        registry.register(w);
        Map<String, String> data = new HashMap<>();
        data.put("instances", Integer.toString(config.desiredInstances()));
        data.put("strategy", config.restartStrategy());
        data.put("cpu", Integer.toString(config.resources().cpuMillicores()));
        data.put("memory", Integer.toString(config.resources().memoryMb()));
        data.put("startup", Long.toString(behaviour.startupTime().toMillis()));
        data.put("failureModel", behaviour.failure().describe());
        data.put("reason", "deploy");
        publish(EventType.WORKLOAD_CREATED, config.name(), null, data);
        for (int i = 0; i < config.desiredInstances(); i++) {
            pm.launch(w, pm.createInstance(w), "deploy");
        }
    }

    /** Manual stop of a whole workload: it stays down and is never restarted automatically. */
    public void stop(String workloadName) {
        Workload w = registry.get(workloadName);
        w.setStopped(true);
        publish(EventType.WORKLOAD_STOPPED, workloadName, null, Map.of("reason", "manual stop"));
        for (ProcessInstance i : w.instances()) {
            pm.stop(w, i, "manual stop");
        }
    }

    /**
     * Manual start of a whole workload (same steps as the real {@code start}): clears the stopped
     * flag and starts every instance that is down, including ones in CRASH_LOOP, with a fresh strategy.
     */
    public void start(String workloadName) {
        Workload w = registry.get(workloadName);
        w.setStopped(false);
        publish(EventType.WORKLOAD_STARTED, workloadName, null, Map.of("reason", "manual start"));
        for (ProcessInstance i : w.instances()) {
            if (i.state().isDown()) {
                pm.launch(w, i, "manual start");
            }
        }
    }

    /** Finds an instance slot by id in any workload. */
    public Optional<ProcessInstance> instance(String instanceId) {
        for (Workload w : registry.all()) {
            Optional<ProcessInstance> i = w.instance(instanceId);
            if (i.isPresent()) {
                return i;
            }
        }
        return Optional.empty();
    }

    /**
     * Ends a running instance so that it counts as a failure (chaos and OOM). The reason shows
     * {@code cause}, and the restart strategy then decides, exactly as after a real crash.
     *
     * @return false if the instance has no live run
     */
    public boolean kill(String instanceId, String cause) {
        return instance(instanceId).map(i -> pm.kill(i, cause)).orElse(false);
    }

    /**
     * Simulated out-of-memory rule: on every node whose estimated memory is over capacity, ends
     * instances (newest placement first) until it fits. Called after chaos raised usage.
     *
     * @return the instance ids that were ended
     */
    public List<String> enforceMemoryLimits(String why) {
        List<String> killed = new ArrayList<>();
        for (WorkerNode node : cluster.nodes()) {
            for (String id : cluster.memoryVictims(node)) {
                if (kill(id, "oom-killed (simulated): " + node.id() + " memory over capacity after " + why)) {
                    killed.add(id);
                }
            }
        }
        return killed;
    }

    /** Publishes an event at the current virtual time, with the current experiment id (Phase 6). */
    public void publish(EventType type, String workload, String instanceId, Map<String, String> data) {
        publisher.publish(bridge.event(type, clock.now(), workload, instanceId, data));
    }

    /** Marks the following events as part of a chaos experiment (null: none). */
    public void setExperiment(String experimentId) {
        bridge.setExperiment(experimentId);
    }

    /** Every event of this simulation so far, in order (Phase 6). */
    public InMemoryEventStore events() {
        return events;
    }

    /** Subscribes another listener to this simulation's events. */
    public void subscribe(EventListener listener) {
        publisher.subscribe(listener);
    }

    /** The metrics collector watching this simulation (Phase 5). */
    public MetricsCollector metrics() {
        return metrics;
    }

    /** Metrics of every workload, desired count taken from its configuration. */
    public List<WorkloadMetrics> workloadMetrics() {
        return registry.all().stream()
                .map(w -> metrics.workload(w.name(), w.config().desiredInstances())).toList();
    }

    /** Advances virtual time by {@code d}, running every event that falls inside it. */
    public void runFor(Duration d) {
        long t0 = System.nanoTime();
        engine.runFor(d);
        realNanos += System.nanoTime() - t0;
    }

    private void record(ProcessInstance inst, StateChange c) {
        transitionsInto.merge(c.to(), 1L, Long::sum);
        if (timeline.size() >= settings.timelineLimit()) {
            droppedTimelineEntries++;
            return;
        }
        String node = c.to() == LifecycleState.RUNNING
                ? cluster.nodeOf(inst.instanceId()).map(WorkerNode::id).orElse("")
                : "";
        timeline.add(new TimelineEntry(Duration.between(START, c.at()), inst.instanceId(),
                c.from(), c.to(), c.reason(), node));
    }

    public Settings settings()          { return settings; }
    public VirtualClock clock()         { return clock; }
    public SimulationEngine engine()    { return engine; }
    public Cluster cluster()            { return cluster; }
    public SimulatedRunner runner()     { return runner; }
    public ProcessRegistry registry()   { return registry; }
    public ProcessManager processes()   { return pm; }

    /** Every recorded lifecycle change, oldest first (up to the timeline limit). Read-only. */
    public List<TimelineEntry> timeline() {
        return Collections.unmodifiableList(timeline);
    }

    /** How many times any instance entered {@code state}, including changes not kept in the timeline. */
    public long transitionsInto(LifecycleState state) {
        return transitionsInto.getOrDefault(state, 0L);
    }

    /** Snapshots of every instance of every workload, sorted by workload then instance. */
    public List<InstanceView> instances() {
        List<InstanceView> all = new ArrayList<>();
        for (Workload w : registry.all()) {
            all.addAll(pm.views(w));
        }
        return all;
    }

    public SimulationSummary summary() {
        List<InstanceView> views = instances();
        Map<LifecycleState, Integer> states = new EnumMap<>(LifecycleState.class);
        long restarts = 0;
        for (InstanceView v : views) {
            states.merge(v.state(), 1, Integer::sum);
            restarts += v.restarts();
        }
        return new SimulationSummary(settings.seed(), settings.scheduler(), clock.elapsed(), realNanos / 1_000_000,
                engine.processedEvents(), registry.all().size(), views.size(),
                transitionsInto(LifecycleState.FAILED), transitionsInto(LifecycleState.EXITED), restarts,
                transitionsInto(LifecycleState.CRASH_LOOP),
                cluster.attempts(), cluster.rejections(), states,
                cluster.nodes().stream().map(WorkerNode::toString).toList(),
                cluster.meanLoad(), cluster.loadImbalance(), droppedTimelineEntries);
    }

    /** Stops the reconciliation loop and ends every virtual run. */
    @Override
    public void close() {
        reconcileLoop.cancel();
        sampleLoop.cancel();
        runner.close();
    }
}
