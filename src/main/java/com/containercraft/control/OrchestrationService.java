package com.containercraft.control;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.evaluation.MetricsCollector;
import com.containercraft.events.EventListener;
import com.containercraft.events.EventLog;
import com.containercraft.events.EventPublisher;
import com.containercraft.events.EventRecorder;
import com.containercraft.events.EventType;
import com.containercraft.events.LifecycleEventBridge;
import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.PolicyEvaluator;
import com.containercraft.evaluation.RecommendationEngine;
import com.containercraft.evaluation.Weights;
import com.containercraft.events.DomainEvent;
import com.containercraft.incident.IncidentManager;
import com.containercraft.incident.IncidentReplayEngine;
import com.containercraft.incident.IncidentScenario;
import com.containercraft.model.Incident;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.health.HealthMonitor;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import com.containercraft.model.ProcessIdentity;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.Workload;
import com.containercraft.persistence.DataDirectoryInUseException;
import com.containercraft.persistence.DataDirectoryLock;
import com.containercraft.persistence.FileStateStore;
import com.containercraft.persistence.ProcessRecord;
import com.containercraft.persistence.ProcessRecordsFile;
import com.containercraft.persistence.WorkloadSpec;
import com.containercraft.persistence.WorkloadsFile;
import com.containercraft.process.InstanceListener;
import com.containercraft.process.ProcessManager;
import com.containercraft.process.ProcessRegistry;
import com.containercraft.recovery.RecoveryManager;
import com.containercraft.recovery.StrategyFactory;
import com.containercraft.runner.OsProcessRunner;
import com.containercraft.util.IdGenerator;
import com.containercraft.util.LogTail;
import com.containercraft.util.RealTaskScheduler;
import com.containercraft.util.TaskScheduler;
import com.containercraft.util.TimeProvider;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The application service behind the CLI (spec: "CLI operations must call application services
 * rather than directly modifying internal data structures"). Each public method is one user
 * action: deploy, start, stop, restart, scale, remove, set-strategy, reconcile, list, status, logs.
 *
 * <p>Composition: it <em>uses</em> a {@link ProcessRegistry} (what is deployed), a
 * {@link ProcessManager} (running processes), a {@link FileStateStore} (saving to disk) and, from
 * Phase 3, a {@link RecoveryManager}, a {@link HealthMonitor} and a {@link ReconciliationEngine},
 * all running on one control thread ({@link TaskScheduler}).
 *
 * <h2>What is saved, and when</h2>
 * <ul>
 *   <li>{@code workloads.json} after every change of desired state.</li>
 *   <li>{@code process-records.json} after every lifecycle change of any instance.</li>
 * </ul>
 *
 * <h2>Thread-safety</h2>
 * User actions come from the CLI thread; automatic actions run on the control thread; exit
 * callbacks arrive on the runner's thread. Instance state is protected by the per-instance lock.
 * Every user action that adds, starts or removes slots holds the workload lock, which the
 * reconciler also needs ({@code tryLock}), so the two never create duplicate replicas.
 */
public final class OrchestrationService implements AutoCloseable {

    /**
     * Timing of the background loops.
     *
     * @param reconcileInterval how often desired and actual instance counts are compared
     * @param healthInterval    how often running instances are health-checked
     */
    public record Settings(Duration reconcileInterval, Duration healthInterval) {
        public static final Settings DEFAULT = new Settings(Duration.ofSeconds(5), Duration.ofSeconds(2));
    }

    private final ProcessRegistry registry;
    private final ProcessManager processes;
    private final FileStateStore store;
    private final IdGenerator ids;
    private final TimeProvider time;
    private final TaskScheduler control;
    private final ReconciliationEngine reconciler;
    private final HealthMonitor health;
    private final MetricsCollector metrics;                    // Phase 5
    private final EventLog eventLog;                           // Phase 6
    private final EventPublisher events = new EventPublisher();
    private final EventRecorder recorder;
    private final LifecycleEventBridge bridge;
    private final List<TaskScheduler.Cancellable> loops = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile boolean savingRecords = true;

    public OrchestrationService(ProcessRegistry registry, ProcessManager processes, FileStateStore store,
                                IdGenerator ids, TimeProvider time, TaskScheduler control) {
        this.registry = Objects.requireNonNull(registry);
        this.processes = Objects.requireNonNull(processes);
        this.store = Objects.requireNonNull(store);
        this.ids = Objects.requireNonNull(ids);
        this.time = Objects.requireNonNull(time);
        this.control = Objects.requireNonNull(control);
        this.reconciler = new ReconciliationEngine(registry, processes);
        this.health = new HealthMonitor(registry, processes);
        processes.addListener(new RecoveryManager(registry, processes, control));
        processes.addListener((inst, change) -> saveRecordsQuietly());
        this.metrics = new MetricsCollector(time, MetricsCollector.Settings.DEFAULT);
        processes.addListener(metrics);
        // Phase 6: every lifecycle change and user action becomes an event in the append-only log.
        this.eventLog = new EventLog(store.dataDir().resolve("events.jsonl"), true);
        this.recorder = new EventRecorder(eventLog);
        events.subscribe(recorder);
        this.bridge = new LifecycleEventBridge(events, IdGenerator::uuid, instanceId -> null);
        processes.addListener(bridge);
    }

    /** Subscribes a listener to all events (Phase 6). */
    public void subscribe(EventListener listener) {
        events.subscribe(listener);
    }

    public EventLog eventLog() {
        return eventLog;
    }

    /** Every event in this data directory's log, in order (Phase 6). */
    public List<EventLog.Stored> events() throws IOException {
        return eventLog.readAll();
    }

    /** Incidents computed from the event log at the current time (Phase 6). */
    public List<Incident> incidents() throws IOException {
        return IncidentManager.withDefaults().incidents(
                events().stream().map(EventLog.Stored::event).toList(), time.now());
    }

    /** Current time of this service's clock. */
    public Instant now() {
        return time.now();
    }

    // ------------------------------------------------------------------ Phase 7: recommendations

    /** A recommendation waiting for the user's {@code approve} or {@code reject}. */
    public record PendingRecommendation(String workload, String from, String to, String reportId) {
    }

    /** What {@link #recommend} produced. */
    public record RecommendationResult(String workload, String incidentId, ComparisonReport report,
                                       RecommendationEngine.Recommendation recommendation, List<Path> files,
                                       Optional<PendingRecommendation> pending) {
    }

    private final Object pendingLock = new Object();           // never held while taking other locks
    private PendingRecommendation pending;

    /**
     * Evaluates strategies against a recorded incident of a workload and recommends one (spec Module L).
     * Changes nothing: if the recommendation differs from the current strategy it is kept as pending
     * until {@link #approveRecommendation} or {@link #rejectRecommendation}. The report is written to
     * {@code <data>/reports/}.
     *
     * @param incidentId   the incident to replay, or null for the workload's latest incident
     * @param alternatives strategies to compare with the current one; empty for the defaults
     * @throws IllegalArgumentException if the workload is unknown or has no incident yet
     */
    public RecommendationResult recommend(String workloadName, String incidentId, List<String> alternatives,
                                          Weights weights) throws IOException {
        String current = registry.get(workloadName).config().restartStrategy();
        List<DomainEvent> all = events().stream().map(EventLog.Stored::event).toList();
        List<Incident> list = IncidentManager.withDefaults().incidents(all, time.now()).stream()
                .filter(i -> i.workload().equals(workloadName)).toList();
        Incident incident;
        if (incidentId != null) {
            incident = list.stream().filter(i -> i.id().equalsIgnoreCase(incidentId.trim())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no incident '" + incidentId + "' of workload "
                            + workloadName + " (see 'incidents')"));
        } else {
            incident = list.stream().reduce((a, b) -> b).orElseThrow(() -> new IllegalArgumentException(
                    "workload " + workloadName + " has no recorded incident yet; nothing to evaluate"));
        }
        List<String> strategies = new ArrayList<>();
        if (isValidStrategy(incident.strategy())) {
            strategies.add(incident.strategy());               // first: lets the reader compare with the recording
        }
        strategies.add(current);
        strategies.addAll(alternatives.isEmpty() ? IncidentReplayEngine.DEFAULT_ALTERNATIVES : alternatives);

        IncidentScenario scenario = new IncidentScenario(new IncidentReplayEngine(IncidentManager.withDefaults(), 42),
                incident, IncidentManager.resources(all, workloadName), null);
        Path dir = store.dataDir().resolve("reports");
        String stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                .withZone(java.time.ZoneOffset.UTC).format(time.now());
        String id = ComparisonReport.freeId(dir, "rec-" + workloadName + "-" + incident.id().toLowerCase() + "-" + stamp);
        ComparisonReport report = new PolicyEvaluator().evaluate(scenario, strategies, 1, 42, id, time.now());
        RecommendationEngine.Recommendation rec = new RecommendationEngine().recommend(report, weights, current);
        List<Path> files = report.write(dir);

        Map<String, String> data = new HashMap<>();
        data.put("incident", incident.id());
        data.put("current", current);
        data.put("recommended", rec.recommended());
        data.put("score", String.format(java.util.Locale.ROOT, "%.3f", rec.scores().get(0).total()));
        data.put("weights", weights.describe());
        data.put("report", files.get(0).toString());
        data.put("reason", rec.change() ? "waiting for approval" : "keep the current strategy");
        events.publish(bridge.event(EventType.RECOMMENDATION_MADE, time.now(), workloadName, null, data));

        PendingRecommendation p = rec.change() ? new PendingRecommendation(workloadName, current, rec.recommended(), id) : null;
        synchronized (pendingLock) {
            pending = p;
        }
        return new RecommendationResult(workloadName, incident.id(), report, rec, files, Optional.ofNullable(p));
    }

    public Optional<PendingRecommendation> pendingRecommendation() {
        synchronized (pendingLock) {
            return Optional.ofNullable(pending);
        }
    }

    /**
     * Applies the pending recommendation through {@link #setStrategy(String, String, String)}: the user
     * approved it. Refused if the workload's strategy was changed after the recommendation was made.
     *
     * @return a message for the user
     * @throws IllegalArgumentException if nothing is pending, or the situation changed
     */
    public String approveRecommendation() {
        PendingRecommendation p;
        synchronized (pendingLock) {
            p = pending;
            pending = null;
        }
        if (p == null) {
            throw new IllegalArgumentException("nothing to approve; run 'recommend <workload>' first");
        }
        String now = registry.find(p.workload()).map(w -> w.config().restartStrategy())
                .orElseThrow(() -> new IllegalArgumentException("workload " + p.workload() + " no longer exists"));
        if (!now.equals(p.from())) {
            throw new IllegalArgumentException("the strategy of " + p.workload() + " changed to " + now
                    + " after the recommendation; run 'recommend " + p.workload() + "' again");
        }
        setStrategy(p.workload(), p.to(), "approved recommendation " + p.reportId());
        events.publish(bridge.event(EventType.RECOMMENDATION_APPROVED, time.now(), p.workload(), null,
                Map.of("from", p.from(), "to", p.to(), "report", p.reportId(), "reason", "approved by the user")));
        return "approved: strategy of " + p.workload() + " is now " + p.to() + " (was " + p.from()
                + "; applies from the next failure)";
    }

    /** Discards the pending recommendation; nothing changes. */
    public String rejectRecommendation() {
        PendingRecommendation p;
        synchronized (pendingLock) {
            p = pending;
            pending = null;
        }
        if (p == null) {
            throw new IllegalArgumentException("nothing to reject; run 'recommend <workload>' first");
        }
        events.publish(bridge.event(EventType.RECOMMENDATION_REJECTED, time.now(), p.workload(), null,
                Map.of("from", p.from(), "to", p.to(), "report", p.reportId(), "reason", "rejected by the user")));
        return "rejected: " + p.workload() + " keeps " + p.from();
    }

    private static boolean isValidStrategy(String s) {
        try {
            StrategyFactory.validate(s);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Publishes a workload-level event with the workload's configuration as data. */
    private void workloadEvent(EventType type, WorkloadConfig c, String reason) {
        Map<String, String> data = new HashMap<>();
        data.put("instances", Integer.toString(c.desiredInstances()));
        data.put("strategy", c.restartStrategy());
        data.put("command", String.join(" ", c.command()));
        data.put("cpu", Integer.toString(c.resources().cpuMillicores()));
        data.put("memory", Integer.toString(c.resources().memoryMb()));
        data.put("health", c.healthCheck().spec());
        data.put("reason", reason);
        events.publish(bridge.event(type, time.now(), c.name(), null, data));
    }

    /**
     * Wires the real components together: real OS processes, files under {@code dataDir}. Locks the
     * data directory first (GUI step 1): only one shell or desktop app may supervise it; the lock is
     * released by {@link #close}.
     *
     * @throws DataDirectoryInUseException if another ContainerCraft already supervises {@code dataDir}
     * @throws java.io.UncheckedIOException if the directory or its lock file cannot be created
     */
    public static OrchestrationService create(Path dataDir) {
        DataDirectoryLock lock;
        try {
            lock = DataDirectoryLock.acquire(dataDir);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("cannot lock the data folder " + dataDir + ": " + e.getMessage(), e);
        }
        try {
            TimeProvider time = TimeProvider.system();
            FileStateStore store = new FileStateStore(dataDir);
            IdGenerator ids = new IdGenerator();
            OsProcessRunner runner = new OsProcessRunner(store.logsDir(), time);
            ProcessManager pm = new ProcessManager(runner, time, ids);
            OrchestrationService s = new OrchestrationService(new ProcessRegistry(), pm, store, ids, time,
                    new RealTaskScheduler("cc-control"));
            s.dataLock = lock;
            return s;
        } catch (RuntimeException e) {
            lock.close();
            throw e;
        }
    }

    private volatile DataDirectoryLock dataLock;               // GUI step 1: one supervisor per data folder

    /**
     * Starts the periodic reconciliation and health-check loops on the control thread. Called by
     * the shell after {@link #restore}. Automatic restarts work without it (they are event-driven).
     */
    public synchronized void startSupervision(Settings settings) {
        if (!loops.isEmpty() || closed.get()) {
            return;
        }
        loops.add(reconciler.start(control, settings.reconcileInterval()));
        loops.add(health.start(control, settings.healthInterval()));
    }

    /** Lets the shell print lifecycle changes as they happen. */
    public void addListener(InstanceListener listener) {
        processes.addListener(listener);
    }

    public FileStateStore store() {
        return store;
    }

    /** The clock used for all timestamps (lets the CLI show "retry in 4s" without calling Instant.now()). */
    public TimeProvider time() {
        return time;
    }

    // ------------------------------------------------------------------ user actions

    /**
     * Checks what {@code WorkloadConfig} cannot check by itself (it does not know the strategies).
     *
     * @throws IllegalArgumentException if the restart strategy is not valid
     */
    public static void validate(WorkloadConfig config) {
        try {
            StrategyFactory.validate(config.restartStrategy());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid restart strategy: " + e.getMessage(), e);
        }
    }

    /**
     * Registers a new workload, saves it, and starts {@code desiredInstances} instances.
     *
     * @throws IllegalArgumentException if the name is taken or the strategy is invalid
     */
    public WorkloadView deploy(WorkloadConfig config) {
        validate(config);
        Workload w = new Workload(config);
        w.lock().lock();                                       // before register: the reconciler must wait
        try {
            registry.register(w);
            saveWorkloads();                                   // the workload survives a crash from here on
            workloadEvent(EventType.WORKLOAD_CREATED, config, "deploy");
            for (int i = 0; i < config.desiredInstances(); i++) {
                processes.launch(w, processes.createInstance(w), "deploy");
            }
            saveWorkloads();                                   // again: records the new instance-id counter
        } finally {
            w.lock().unlock();
        }
        return view(w);
    }

    /**
     * Stops every instance and marks the workload as stopped. It stays down, even across restarts
     * of ContainerCraft, until the user runs {@link #start}. Pending automatic restarts are cancelled.
     */
    public WorkloadView stop(String name) {
        return withLock(name, w -> {
            w.setStopped(true);
            saveWorkloads();                                   // save the intent before acting on it
            workloadEvent(EventType.WORKLOAD_STOPPED, w.config(), "manual stop");
            processes.stopAll(w, w.instances(), "manual stop");
        });
    }

    /**
     * Clears the stopped flag and starts every instance that is down (including ones in CRASH_LOOP),
     * creating slots until there are {@code desiredInstances}. Running instances are left alone.
     */
    public WorkloadView start(String name) {
        return withLock(name, w -> {
            w.setStopped(false);
            saveWorkloads();
            workloadEvent(EventType.WORKLOAD_STARTED, w.config(), "manual start");
            bringUp(w, "manual start");
        });
    }

    /** Stops all instances, then starts them again (same slots, new processes, fresh strategies). */
    public WorkloadView restart(String name) {
        return withLock(name, w -> {
            w.setStopped(false);
            saveWorkloads();
            workloadEvent(EventType.WORKLOAD_RESTARTED, w.config(), "manual restart");
            processes.stopAll(w, w.instances(), "manual restart");
            bringUp(w, "manual restart");
        });
    }

    /**
     * Changes the desired number of instances. Scaling up starts new slots (unless the workload is
     * stopped); scaling down stops and removes the highest-numbered slots.
     */
    public WorkloadView scale(String name, int instances) {
        return withLock(name, w -> {
            w.updateConfig(w.config().toBuilder().desiredInstances(instances).build());  // validates >= 0
            saveWorkloads();
            workloadEvent(EventType.WORKLOAD_SCALED, w.config(), "scale to " + instances);
            List<ProcessInstance> slots = w.instances();
            if (slots.size() > instances) {
                List<ProcessInstance> extra = slots.subList(instances, slots.size());
                processes.stopAll(w, extra, "scale down");
                extra.forEach(i -> w.removeInstance(i.instanceId()));
                saveRecordsQuietly();
            } else if (!w.isStopped()) {
                bringUp(w, "scale up");
            }
        });
    }

    /**
     * Changes the restart strategy (the user approves a policy change; spec Module L). Running
     * instances keep running; their strategy memory is reset and the new strategy applies to the
     * next failure.
     *
     * @throws IllegalArgumentException if the strategy is not valid
     */
    public WorkloadView setStrategy(String name, String strategy) {
        return setStrategy(name, strategy, "set-strategy");
    }

    /** {@link #setStrategy(String, String)} with the reason recorded in the STRATEGY_CHANGED event. */
    public WorkloadView setStrategy(String name, String strategy, String reason) {
        StrategyFactory.validate(strategy);
        return withLock(name, w -> {
            w.updateConfig(w.config().toBuilder().restartStrategy(strategy.trim()).build());
            saveWorkloads();
            workloadEvent(EventType.STRATEGY_CHANGED, w.config(), reason);
            for (ProcessInstance i : w.instances()) {
                synchronized (i) {
                    i.resetStrategy();
                }
            }
        });
    }

    /** Stops every instance and forgets the workload. Its log files stay on disk. */
    public void remove(String name) {
        withLock(name, w -> {
            processes.stopAll(w, w.instances(), "remove");
            workloadEvent(EventType.WORKLOAD_REMOVED, w.config(), "remove");
            registry.unregister(name);
            saveWorkloads();
            saveRecordsQuietly();
        });
    }

    /**
     * Runs one reconciliation pass now, on the control thread (so it cannot overlap a periodic
     * pass), and waits for it.
     *
     * @return the actions taken; empty if every workload already matches its desired state
     */
    public List<ReconciliationEngine.Action> reconcileNow() {
        CompletableFuture<List<ReconciliationEngine.Action>> result = new CompletableFuture<>();
        control.execute(() -> {
            try {
                result.complete(reconciler.reconcileOnce());
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            }
        });
        try {
            return result.get(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while reconciling", e);
        } catch (Exception e) {
            throw new IllegalStateException("reconcile failed: " + e.getMessage(), e);
        }
    }

    /**
     * Live metrics since this shell started (Phase 5), for one workload or all of them.
     *
     * @param name a workload name, or null for every deployed workload
     * @throws IllegalArgumentException if no workload has this name
     */
    public List<WorkloadMetrics> metrics(String name) {
        List<Workload> ws = name == null ? registry.all() : List.of(registry.get(name));
        return ws.stream().map(w -> metrics.workload(w.name(), w.config().desiredInstances())).toList();
    }

    /**
     * Real-process chaos (spec Module G, ProcessCrash): ends one running instance abruptly so that
     * it counts as a failure and its restart strategy is exercised.
     *
     * <p>Safety: only an instance of a workload deployed in this ContainerCraft can be named, and the
     * process is ended through the handle ContainerCraft got when it launched it, never by PID
     * lookup. Without {@code confirmed} nothing happens; the message says what would happen.
     *
     * @return a message for the user
     * @throws IllegalArgumentException if no deployed workload has this instance, or it is not running
     */
    public String chaosCrash(String instanceId, boolean confirmed) {
        ProcessInstance inst = registry.all().stream()
                .map(w -> w.instance(instanceId)).flatMap(Optional::stream).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no deployed workload has an instance '" + instanceId + "'"));
        long pid;
        synchronized (inst) {
            if (inst.state() != LifecycleState.RUNNING && inst.state() != LifecycleState.UNHEALTHY) {
                throw new IllegalArgumentException(instanceId + " is " + inst.state() + ", not running; nothing to crash");
            }
            pid = inst.identity().map(ProcessIdentity::pid).orElse(-1L);
        }
        if (!confirmed) {
            return "This would forcibly end " + instanceId + " (pid " + pid + ", launched by ContainerCraft) "
                    + "as a simulated crash; its restart strategy then decides what happens. "
                    + "Repeat with --confirm to do it.";
        }
        Map<String, String> chaosData = new HashMap<>();
        chaosData.put("scenario", "crash");
        chaosData.put("detail", "process crash requested by user (pid " + pid + ")");
        events.publish(bridge.event(EventType.CHAOS_INJECTED, time.now(), inst.workloadName(), instanceId, chaosData));
        if (!processes.kill(inst, "chaos: process crash requested by user")) {
            throw new IllegalArgumentException(instanceId + " has no live process; nothing to crash");
        }
        return "chaos: ended " + instanceId + " (pid " + pid + ")";
    }

    public List<WorkloadView> list() {
        return registry.all().stream().map(this::view).toList();
    }

    /** @throws IllegalArgumentException if no workload has this name */
    public WorkloadView status(String name) {
        return view(registry.get(name));
    }

    /**
     * Last {@code lines} lines of an instance's stdout or stderr log.
     *
     * @param instanceId the instance, or {@code null} for the workload's first instance
     */
    public List<String> logs(String name, String instanceId, int lines, boolean stderr) throws IOException {
        Workload w = registry.get(name);
        String id = instanceId;
        if (id == null) {
            id = w.instances().stream().findFirst().map(ProcessInstance::instanceId)
                    .orElseThrow(() -> new IllegalArgumentException("workload '" + name + "' has no instances"));
        } else if (w.instance(id).isEmpty()) {
            throw new IllegalArgumentException("workload '" + name + "' has no instance '" + id + "'");
        }
        return LogTail.lastLines(logFile(name, id, stderr), lines);
    }

    /** Where {@code OsProcessRunner} writes an instance's log (same layout, see its Javadoc). */
    public Path logFile(String workload, String instanceId, boolean stderr) {
        return store.logsDir().resolve(workload).resolve(instanceId + (stderr ? ".err.log" : ".out.log"));
    }

    /** Runs {@code action} on the named workload while holding its lock, then returns its view. */
    private WorkloadView withLock(String name, java.util.function.Consumer<Workload> action) {
        Workload w = registry.get(name);
        w.lock().lock();
        try {
            action.accept(w);
        } finally {
            w.lock().unlock();
        }
        return view(w);
    }

    /**
     * Starts every slot that is down and creates new slots up to {@code desiredInstances}. If new
     * slots were created, saves {@code workloads.json} again so the instance-id counter on disk is
     * never behind the ids in use. Caller holds the workload lock.
     */
    private void bringUp(Workload w, String reason) {
        for (ProcessInstance i : w.instances()) {
            if (i.state().isDown()) {
                processes.launch(w, i, reason);
            }
        }
        boolean created = false;
        for (int n = w.instances().size(); n < w.config().desiredInstances(); n++) {
            processes.launch(w, processes.createInstance(w), reason);
            created = true;
        }
        if (created) {
            saveWorkloads();
        }
    }

    private WorkloadView view(Workload w) {
        return new WorkloadView(w.config(), w.isStopped(), processes.views(w));
    }

    // ------------------------------------------------------------------ startup and shutdown

    /**
     * Loads saved state on startup.
     * <ol>
     *   <li>Reads {@code workloads.json}. If it cannot be read, this throws: the shell must not start
     *       and later overwrite the user's saved workloads with an empty list.</li>
     *   <li>Reads {@code process-records.json} and looks for <b>orphans</b>: processes from an earlier
     *       run of ContainerCraft that are still alive (possible if the JVM was killed). A process is
     *       treated as ours only if both PID and OS start time match; it is then stopped, because
     *       it can no longer be supervised. Anything that cannot be verified is left alone.</li>
     *   <li>Registers the workloads and, if {@code autostart} is true, starts the instances of every
     *       workload that the user had not stopped.</li>
     * </ol>
     *
     * @throws IOException if {@code workloads.json} exists but cannot be read
     */
    public RestoreReport restore(boolean autostart) throws IOException {
        WorkloadsFile saved = store.loadWorkloads();
        List<String> warnings = new ArrayList<>();
        EventLog.Recovery rec = eventLog.recover();            // Phase 6: refuses a damaged log
        if (rec.repaired()) {
            warnings.add("event log: " + rec.detail());
        }
        List<String> orphans = stopOrphans(warnings);

        saved.instanceCounters().forEach(ids::ensureAbove);
        List<String> names = new ArrayList<>();
        for (WorkloadSpec spec : saved.workloads()) {
            try {
                WorkloadConfig config = spec.toConfig();
                validate(config);
                Workload w = new Workload(config);
                w.setStopped(spec.stopped());
                registry.register(w);
                names.add(w.name());
                workloadEvent(EventType.WORKLOAD_RESTORED, config, spec.stopped() ? "restore (stopped)" : "restore");
            } catch (RuntimeException e) {                     // invalid hand-edited entry or duplicate
                warnings.add("skipped saved workload '" + spec.name() + "': " + e.getMessage());
            }
        }

        List<String> started = new ArrayList<>();
        if (autostart) {
            for (Workload w : registry.all()) {
                if (!w.isStopped()) {
                    w.lock().lock();
                    try {
                        bringUp(w, "restore");
                    } finally {
                        w.lock().unlock();
                    }
                    w.instances().stream()
                            .filter(i -> i.state() == LifecycleState.RUNNING)
                            .forEach(i -> started.add(i.instanceId()));
                }
            }
        }
        saveWorkloads();                                       // records counters, drops skipped entries
        saveRecordsQuietly();
        return new RestoreReport(names, started, orphans, warnings);
    }

    private List<String> stopOrphans(List<String> warnings) {
        ProcessRecordsFile records;
        try {
            records = store.loadProcessRecords();
        } catch (IOException e) {
            warnings.add("ignored unreadable " + store.processRecordsFile() + ": " + e.getMessage());
            return List.of();
        }
        List<String> stopped = new ArrayList<>();
        for (ProcessRecord r : records.records()) {
            Optional<ProcessIdentity> id = r.identity();
            if (id.isEmpty()) {
                continue;
            }
            if (!id.get().isVerifiable()) {
                if (ProcessHandle.of(r.pid()).map(ProcessHandle::isAlive).orElse(false)) {
                    warnings.add("left PID " + r.pid() + " (" + r.instanceId()
                            + ") alone: no start time saved, cannot prove it is ours");
                }
                continue;
            }
            id.get().findLive().ifPresent(h -> {
                terminate(h, Duration.ofSeconds(5));
                stopped.add(r.instanceId() + " (pid " + r.pid() + ")");
            });
        }
        return stopped;
    }

    /** Stops a verified orphan and its children: polite first, forced after {@code grace}. */
    private static void terminate(ProcessHandle h, Duration grace) {
        List<ProcessHandle> children = h.descendants().toList();
        h.destroy();
        children.forEach(ProcessHandle::destroy);
        try {
            h.onExit().get(grace.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            h.destroyForcibly();
        }
        children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
    }

    /**
     * Shuts down: first stops the control thread (so no automatic restart can start during
     * shutdown), then stops every instance in parallel and releases the runner. Workloads stay
     * deployed and keep their stopped flag, so the next {@link #restore} brings back exactly what was
     * running. Idempotent: safe to call from both the {@code exit} command and a shutdown hook.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (this) {
            loops.forEach(TaskScheduler.Cancellable::cancel);
        }
        if (control instanceof AutoCloseable c) {
            try {
                c.close();
            } catch (Exception e) {
                System.err.println("[containercraft] could not stop the control thread: " + e);
            }
        }
        for (Workload w : registry.all()) {
            processes.stopAll(w, w.instances(), "shutdown");
        }
        saveRecordsQuietly();
        savingRecords = false;
        processes.runner().close();
        try {
            eventLog.close();
        } catch (IOException e) {
            System.err.println("[containercraft] could not close the event log: " + e.getMessage());
        }
        DataDirectoryLock l = dataLock;                        // last: everything is saved and stopped
        if (l != null) {
            l.close();
        }
    }

    // ------------------------------------------------------------------ saving

    private synchronized void saveWorkloads() {
        List<WorkloadSpec> specs = registry.all().stream()
                .map(w -> WorkloadSpec.from(w.config(), w.isStopped()))
                .toList();
        try {
            store.saveWorkloads(new WorkloadsFile(WorkloadsFile.VERSION, specs, ids.snapshot()));
        } catch (IOException e) {
            throw new UncheckedIOException("could not save " + store.workloadsFile(), e);
        }
    }

    /** Saves the process records; a failure is reported but does not stop supervision. */
    private synchronized void saveRecordsQuietly() {
        if (!savingRecords) {
            return;
        }
        List<ProcessRecord> records = registry.all().stream()
                .flatMap(w -> processes.views(w).stream())
                .sorted(Comparator.comparing(InstanceView::workload))
                .map(ProcessRecord::from)
                .toList();
        try {
            if (records.isEmpty() && !Files.exists(store.processRecordsFile())) {
                return;
            }
            store.saveProcessRecords(new ProcessRecordsFile(ProcessRecordsFile.VERSION, time.now(), records));
        } catch (IOException e) {
            System.err.println("[containercraft] could not save process records: " + e.getMessage());
        }
    }

    /** For tests: waits until the control thread has run everything that is due now. */
    void awaitControlIdle() throws InterruptedException {
        if (control instanceof RealTaskScheduler r) {
            r.drain();
        }
    }
}
