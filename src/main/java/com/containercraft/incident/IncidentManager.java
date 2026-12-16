package com.containercraft.incident;

import com.containercraft.evaluation.MetricsCollector;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventType;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.Incident;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Groups failure events into incidents (spec Module I). A pure projection of the event log: the same
 * events always give the same incidents, with the same ids.
 *
 * <h2>Grouping rules (per workload)</h2>
 * <ol>
 *   <li>A <b>failure</b> (PROCESS_CRASHED, or HEALTH_CHECK_FAILED) opens an incident if the workload
 *       has none open. A crash of an instance that was already UNHEALTHY is the same problem and is
 *       not counted twice.</li>
 *   <li>Every later failure of any instance of that workload joins the open incident; the instance
 *       becomes one of its {@code instances}.</li>
 *   <li>The incident is <b>RESOLVED</b> when every one of its instances is up (RUNNING and ready) and
 *       no new failure happens for the <b>stability window</b> (30 s, the same window as the metrics).
 *       Its end is the moment the last of them came up.</li>
 *   <li>If one of its instances is stopped (manual stop, scale down, remove, shutdown) while it is
 *       open: RESOLVED at the moment all came up if they were all up at that moment; otherwise
 *       <b>ABANDONED</b> at the stop.</li>
 *   <li>Otherwise it is <b>OPEN</b>: still failing, waiting in CRASH_LOOP, or recovered for less
 *       than the stability window when the incidents are computed.</li>
 * </ol>
 * A failure after a RESOLVED incident starts a new one. Kind: one failure = SINGLE_FAILURE; more =
 * REPEATED_FAILURE; any CRASH_LOOP entry = CRASH_LOOP.
 */
public final class IncidentManager {

    private final Duration stabilityWindow;

    public IncidentManager(Duration stabilityWindow) {
        if (stabilityWindow == null || stabilityWindow.isNegative() || stabilityWindow.isZero()) {
            throw new IllegalArgumentException("stabilityWindow must be > 0");
        }
        this.stabilityWindow = stabilityWindow;
    }

    /** Uses the metrics' stability window (30 s), so incidents and metrics agree on "recovered". */
    public static IncidentManager withDefaults() {
        return new IncidentManager(MetricsCollector.Settings.DEFAULT.stabilityWindow());
    }

    public Duration stabilityWindow() {
        return stabilityWindow;
    }

    /**
     * All incidents in the events, oldest first.
     *
     * @param now the time the incidents are computed at (the live clock in the shell; the last event's
     *            time when reading a log file offline). Never earlier than the last event.
     */
    public List<Incident> incidents(List<DomainEvent> events, Instant now) {
        Instant end = now;
        if (!events.isEmpty() && events.get(events.size() - 1).at().isAfter(end)) {
            end = events.get(events.size() - 1).at();
        }
        Map<String, WorkloadState> workloads = new HashMap<>();
        List<Builder> finished = new ArrayList<>();
        for (DomainEvent e : events) {
            if ("*".equals(e.workload())) {
                continue;                                      // node-level chaos, no workload
            }
            WorkloadState ws = workloads.computeIfAbsent(e.workload(), k -> new WorkloadState());
            if (ws.open != null) {
                tryResolve(ws, e.at(), finished);
            }
            if (e.type().isLifecycle() && e.instanceId() != null) {
                lifecycle(ws, e, finished);
            } else {
                workloadEvent(ws, e, finished);
            }
        }
        for (WorkloadState ws : workloads.values()) {
            if (ws.open != null) {
                tryResolve(ws, end, finished);
            }
            if (ws.open != null) {
                finish(ws, Incident.Status.OPEN, null, end, "", finished);
            }
        }
        finished.sort((a, b) -> a.start.compareTo(b.start) != 0 ? a.start.compareTo(b.start)
                : Long.compare(a.order, b.order));
        List<Incident> result = new ArrayList<>();
        for (int i = 0; i < finished.size(); i++) {
            result.add(finished.get(i).build(String.format(Locale.ROOT, "INC-%03d", i + 1)));
        }
        return result;
    }

    /** Finds one incident by id (case does not matter). */
    public Optional<Incident> find(List<DomainEvent> events, Instant now, String id) {
        return incidents(events, now).stream().filter(i -> i.id().equalsIgnoreCase(id.trim())).findFirst();
    }

    /** The events of the incident's workload between its start and its end (its timeline). */
    public static List<DomainEvent> timeline(List<DomainEvent> events, Incident incident) {
        Instant to = incident.end().orElse(incident.observedUntil());
        return events.stream()
                .filter(e -> e.workload().equals(incident.workload()))
                .filter(e -> !e.at().isBefore(incident.start()) && !e.at().isAfter(to))
                .toList();
    }

    // ------------------------------------------------------------------ event handling

    private void workloadEvent(WorkloadState ws, DomainEvent e, List<Builder> finished) {
        e.get("instances").ifPresent(v -> ws.desired = Integer.parseInt(v));
        e.get("strategy").ifPresent(v -> ws.strategy = v);
        if (e.type() == EventType.WORKLOAD_REMOVED && ws.open != null) {
            stopped(ws, e.at(), "remove", finished);
        }
        if (e.type() == EventType.WORKLOAD_RESTORED) {
            // A new supervisor run. If the last one was killed (no "shutdown" stops in the log), its
            // instances still look up here: they are not ours any more, so end them now. Otherwise one
            // stale "up" instance would hide all later downtime and keep an incident open for ever.
            if (ws.open != null) {
                stopped(ws, e.at(), "supervisor restarted", finished);
            }
            for (Instant[] period : ws.openUp.values()) {
                period[1] = e.at();
            }
            ws.openUp.clear();
            ws.launchAt.clear();
        }
        if (ws.open != null && e.experiment() != null && ws.open.experiment == null) {
            ws.open.experiment = e.experiment();
        }
    }

    private void lifecycle(WorkloadState ws, DomainEvent e, List<Builder> finished) {
        String id = e.instanceId();
        LifecycleState from = e.from().orElseThrow();
        LifecycleState to = e.to().orElseThrow();

        // Up period that was open just before this event (for "how long was it up when it failed").
        Instant[] up = ws.openUp.get(id);
        Optional<Duration> upFor = up != null && !up[0].isAfter(e.at())
                ? Optional.of(Duration.between(up[0], e.at())) : Optional.empty();

        if (from == LifecycleState.RUNNING && up != null) {     // leaving RUNNING ends the up period
            ws.openUp.remove(id);
            if (up[0].isBefore(e.at())) {
                up[1] = e.at();
            } else {
                ws.ups.remove(up);                             // never became ready
            }
        }
        if (to == LifecycleState.STARTING || to == LifecycleState.RESTARTING) {
            ws.launchAt.put(id, e.at());
        }
        if (to == LifecycleState.RUNNING) {
            Instant ready = e.get("readyAt").map(Instant::parse).orElse(e.at());
            Instant start = ready.isAfter(e.at()) ? ready : e.at();
            Instant[] period = {start, null};
            ws.openUp.put(id, period);
            ws.ups.add(period);
            Instant launched = ws.launchAt.remove(id);
            if (launched != null && (from == LifecycleState.STARTING || from == LifecycleState.RESTARTING)) {
                ws.startups.add(Duration.between(launched, start));
            }
        }

        boolean failure = e.type() == EventType.HEALTH_CHECK_FAILED
                || (e.type() == EventType.PROCESS_CRASHED && from != LifecycleState.UNHEALTHY);
        if (failure) {
            if (ws.open == null) {
                ws.open = new Builder(ws, e, ws.nextOrder++);
            }
            Builder b = ws.open;
            b.instances.add(id);
            b.failures++;
            b.failureEventIds.add(e.id());
            b.points.add(new Incident.FailurePoint(id, e.at(), upFor));
            if (b.experiment == null && e.experiment() != null) {
                b.experiment = e.experiment();
            }
        } else if (ws.open != null && ws.open.instances.contains(id)) {
            Builder b = ws.open;
            switch (e.type()) {
                case PROCESS_CRASHED -> b.failureEventIds.add(e.id());     // crash of an UNHEALTHY instance
                case CRASH_LOOP_ENTERED -> {
                    b.crashLoops++;
                    b.failureEventIds.add(e.id());
                }
                case RESTART_STARTED -> {
                    b.restarts++;
                    b.recoveryEventIds.add(e.id());
                }
                case PROCESS_STARTING -> {
                    // Automatic restarts go through RESTARTING; STARTING inside an open incident is
                    // always a person's start (e.g. "start" after a crash loop). The replay repeats it.
                    b.manualStarts.add(e.at());
                    b.recoveryEventIds.add(e.id());
                }
                case RESTART_REQUESTED, RESTART_COMPLETED, HEALTH_RECOVERED, PROCESS_STARTED ->
                        b.recoveryEventIds.add(e.id());
                // A stop: STOPPING for a live run; straight to STOPPED from BACKOFF, CRASH_LOOP, FAILED.
                case PROCESS_STOPPING -> stopped(ws, e.at(), e.get("reason").orElse("stopped"), finished);
                case PROCESS_STOPPED -> {
                    if (from != LifecycleState.STOPPING) {
                        stopped(ws, e.at(), e.get("reason").orElse("stopped"), finished);
                    }
                }
                default -> {
                }
            }
        }
        if (ws.open != null) {
            ws.open.allUpSince = allUpSince(ws, ws.open.instances);
        }
    }

    /** When every given instance is up: the latest of their up starts; null if one is not up. */
    private static Instant allUpSince(WorkloadState ws, Set<String> instances) {
        Instant latest = null;
        for (String id : instances) {
            Instant[] up = ws.openUp.get(id);
            if (up == null) {
                return null;
            }
            if (latest == null || up[0].isAfter(latest)) {
                latest = up[0];
            }
        }
        return latest;
    }

    private void tryResolve(WorkloadState ws, Instant at, List<Builder> finished) {
        Instant since = ws.open.allUpSince;
        if (since != null && !at.isBefore(since.plus(stabilityWindow))) {
            finish(ws, Incident.Status.RESOLVED, since, at, "recovered", finished);
        }
    }

    private void stopped(WorkloadState ws, Instant at, String reason, List<Builder> finished) {
        Instant since = ws.open.allUpSince;
        if (since != null && !since.isAfter(at)) {
            finish(ws, Incident.Status.RESOLVED, since, at, "recovered (then stopped: " + reason + ")", finished);
        } else {
            finish(ws, Incident.Status.ABANDONED, at, at, "stopped before recovery: " + reason, finished);
        }
    }

    private static void finish(WorkloadState ws, Incident.Status status, Instant end, Instant observedUntil,
                               String reason, List<Builder> finished) {
        Builder b = ws.open;
        ws.open = null;
        b.status = status;
        b.end = end;
        b.observedUntil = observedUntil;
        b.endReason = reason;
        Instant to = end != null ? end : observedUntil;
        List<Instant[]> ups = new ArrayList<>();
        for (Instant[] u : ws.ups) {
            ups.add(new Instant[]{u[0], u[1] == null ? to : u[1]});
        }
        b.downtime = MetricsCollector.downtime(ups, b.desired, b.start, to);
        List<Duration> s = new ArrayList<>(ws.startups);
        s.sort(null);
        b.startup = s.isEmpty() ? Duration.ZERO : s.get(s.size() / 2);
        finished.add(b);
    }

    // ------------------------------------------------------------------ state

    private static final class WorkloadState {
        int desired = 1;
        String strategy = "?";
        final List<Instant[]> ups = new ArrayList<>();            // all up periods; end null = still up
        final Map<String, Instant[]> openUp = new HashMap<>();
        final Map<String, Instant> launchAt = new HashMap<>();
        final List<Duration> startups = new ArrayList<>();
        Builder open;
        long nextOrder;
    }

    private static final class Builder {
        final long order;
        final String workload;
        final Instant start;
        final String cause;
        final String causeDetail;
        final String strategy;
        final int desired;
        String experiment;
        final Set<String> instances = new LinkedHashSet<>();
        final List<String> failureEventIds = new ArrayList<>();
        final List<String> recoveryEventIds = new ArrayList<>();
        final List<Incident.FailurePoint> points = new ArrayList<>();
        final List<Instant> manualStarts = new ArrayList<>();
        int failures;
        int restarts;
        int crashLoops;
        Instant allUpSince;
        Incident.Status status;
        Instant end;
        Instant observedUntil;
        String endReason;
        Duration downtime;
        Duration startup;

        Builder(WorkloadState ws, DomainEvent first, long order) {
            this.order = order;
            this.workload = first.workload();
            this.start = first.at();
            this.cause = cause(first);
            this.causeDetail = first.get("reason").orElse("");
            this.strategy = ws.strategy;
            this.desired = ws.desired;
        }

        Incident build(String id) {
            Incident.Kind kind = crashLoops > 0 ? Incident.Kind.CRASH_LOOP
                    : failures > 1 ? Incident.Kind.REPEATED_FAILURE : Incident.Kind.SINGLE_FAILURE;
            return new Incident(id, workload, start, Optional.ofNullable(end), status, kind, cause, causeDetail,
                    strategy, Optional.ofNullable(experiment), instances, desired, failures, restarts, crashLoops,
                    downtime, observedUntil, failureEventIds, recoveryEventIds, points, startup, endReason,
                    manualStarts);
        }
    }

    /** Short cause category of the first failure. */
    static String cause(DomainEvent first) {
        if (first.type() == EventType.HEALTH_CHECK_FAILED) {
            return "health check";
        }
        String reason = first.get("reason").orElse("").toLowerCase(Locale.ROOT);
        if (reason.contains("oom-killed")) {
            return "oom (simulated)";
        }
        if (reason.startsWith("chaos")) {
            return "chaos";
        }
        if (reason.startsWith("launch failed")) {
            return "launch failure";
        }
        return first.get("exitCode").map(c -> "crash (exit code " + c + ")").orElse("crash");
    }

    /** The workload's restart strategy according to its last workload event (deploy, restore, set-strategy). */
    public static Optional<String> currentStrategy(List<DomainEvent> events, String workload) {
        String s = null;
        for (DomainEvent e : events) {
            if (Objects.equals(e.workload(), workload) && e.instanceId() == null
                    && e.type() != EventType.RECOMMENDATION_MADE && e.get("strategy").isPresent()) {
                s = e.get("strategy").get();
            }
        }
        return Optional.ofNullable(s);
    }

    /** Resources recorded for a workload (cpu millicores, memory MB) from its events; defaults if none. */
    public static int[] resources(List<DomainEvent> events, String workload) {
        int[] r = {250, 128};
        for (DomainEvent e : events) {
            if (Objects.equals(e.workload(), workload) && e.instanceId() == null) {
                e.get("cpu").ifPresent(v -> r[0] = Integer.parseInt(v));
                e.get("memory").ifPresent(v -> r[1] = Integer.parseInt(v));
            }
        }
        return r;
    }
}
