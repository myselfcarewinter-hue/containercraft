package com.containercraft.incident;

import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.events.DomainEvent;
import com.containercraft.model.Incident;
import com.containercraft.model.WorkerNode;
import com.containercraft.recovery.StrategyFactory;
import com.containercraft.simulation.FailureModel;
import com.containercraft.simulation.SimulatedWorkload;
import com.containercraft.simulation.Simulation;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Replays a recorded incident in the simulation under the original and other restart strategies
 * (spec Module J; risk B1 in the spec review).
 *
 * <h2>What is replayed: the outside failure conditions, never the old restart decisions</h2>
 * The engine extracts a <b>failure model</b> from the incident ({@link #model}). Which kind depends
 * on the recorded cause:
 *
 * <p><b>External kills</b> (cause {@code chaos} or {@code oom (simulated)}): something outside the
 * process ended it at certain times. The replay ends the instance at the same times (after the
 * lead-in), through the same path the chaos injector uses, but only if it has a live run at that
 * moment. A slower or faster strategy may therefore be hit fewer times, just as with real chaos.
 *
 * <p><b>Crashes of the process itself</b> (any other cause). A real crash has no recorded cause,
 * only its timing, so the model is:
 * <ul>
 *   <li><b>first failure</b> of each failed instance, at the same offset from the incident start as
 *       in the recording (after a lead-in, see below);</li>
 *   <li><b>uptime</b>: the median time a restarted run stayed up before failing again;</li>
 *   <li><b>fault duration</b>: from the first to the last recorded failure. Runs that become ready
 *       within it fail after the uptime; runs that become ready later stay up. If the incident never
 *       recovered (OPEN or ABANDONED) the fault is assumed to last the whole replay.</li>
 * </ul>
 * Each strategy then runs against the same model in a fresh simulation and makes its own decisions
 * (when to restart, when to give up). The workload's desired instance count, resources and startup
 * time (median from the log) are recreated; instances that did not fail stay healthy.
 *
 * <p><b>Manual starts:</b> if a person started a failed instance again while the incident was open
 * (for example after the strategy gave up), the replay starts the workload again at the same offset.
 * That is an outside action too, like a failure; the strategy's own restarts are never copied.
 *
 * <p><b>Lead-in:</b> the simulated workload is deployed at time 0 and the first failure happens
 * after its startup time + {@value #LEAD_IN_SECONDS} s, so it starts from the healthy state it had
 * before the incident.
 *
 * <p><b>Known simplifications</b> (also printed with every report): health-check failures are
 * replayed as crashes; the uptime is one median value, not each run's own; recorded timings of real
 * processes include OS jitter, so the replay with the original strategy matches within tolerances
 * (risk B9), not exactly.
 */
public final class IncidentReplayEngine {

    public static final int LEAD_IN_SECONDS = 10;
    /** Strategies tried when none are given: one of each kind, with the documented defaults. */
    public static final List<String> DEFAULT_ALTERNATIVES = List.of(
            "always:delay=1s", "backoff:initial=1s,max=30s,attempts=5", "circuit-breaker:threshold=3,window=60s,cooldown=30s");
    /** Replay runs this long after the fault window, so slow strategies have time to recover. */
    public static final Duration AFTER_FAULT = Duration.ofMinutes(5);
    /** Longest replay of a fault that never ended (the recorded observation window, capped). */
    public static final Duration MAX_OBSERVED = Duration.ofHours(1);

    /**
     * The failure model of one incident, in simulation time (from the simulation start).
     *
     * @param startup        startup time of every run (median launch-to-ready time from the log)
     * @param externalKills  true: replay {@code kills} as external kills; false: uptime model
     * @param kills          external kills: (simulated instance id, time) in order; empty otherwise
     * @param firstFailureAt uptime model: simulated instance id to the time of its first failure
     * @param uptime         how long a run that becomes ready during the fault stays up
     * @param faultEnd       runs that become ready from this time on do not fail
     * @param faultPersists  true if the recorded incident never recovered
     * @param duration       how long each replay runs
     * @param manualStarts   times (since the simulation start) at which a person started the workload again
     */
    public record ReplayModel(Duration startup, boolean externalKills, List<Kill> kills,
                              Map<String, Duration> firstFailureAt, Duration uptime,
                              Duration faultEnd, boolean faultPersists, Duration duration,
                              List<Duration> manualStarts) {
        public ReplayModel {
            kills = List.copyOf(kills);
            manualStarts = List.copyOf(manualStarts);
            firstFailureAt = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(firstFailureAt));
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            if (externalKills) {
                sb.append("external kills (replayed at the recorded times, if the instance is running): startup ")
                        .append(Durations.format(startup)).append(", kills at");
                kills.forEach(k -> sb.append(' ').append(k.instanceId()).append('@').append(Durations.format(k.at())));
                return sb.append(starts()).append(", replay length ").append(Durations.format(duration)).toString();
            }
            sb.append("process crashes (uptime model): startup ").append(Durations.format(startup)).append(", first failure at");
            firstFailureAt.forEach((id, at) -> sb.append(' ').append(id).append('=').append(Durations.format(at)));
            sb.append(", uptime per run ").append(Durations.format(uptime)).append(", fault ")
                    .append(faultPersists ? "persists (the recorded incident never recovered)"
                            : "ends at " + Durations.format(faultEnd))
                    .append(starts()).append(", replay length ").append(Durations.format(duration));
            return sb.toString();
        }

        private String starts() {
            if (manualStarts.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder(", started again by hand at");
            manualStarts.forEach(a -> sb.append(' ').append(Durations.format(a)));
            return sb.toString();
        }
    }

    /** One external kill of the replay: which simulated instance, at what time since the start. */
    public record Kill(String instanceId, Duration at) {
    }

    /** Outcome of one strategy. */
    public record Result(String strategy, boolean original, List<Incident> incidents, WorkloadMetrics metrics,
                         List<DomainEvent> events) {

        public int failures() {
            return incidents.stream().mapToInt(Incident::failures).sum();
        }

        public int restarts() {
            return incidents.stream().mapToInt(Incident::restartAttempts).sum();
        }

        public int crashLoops() {
            return incidents.stream().mapToInt(Incident::crashLoopEntries).sum();
        }

        public Duration downtime() {
            return incidents.stream().map(Incident::downtime).reduce(Duration.ZERO, Duration::plus);
        }

        /** First incident start to last incident end, if every incident was resolved. */
        public Optional<Duration> recovery() {
            if (incidents.isEmpty() || incidents.stream().anyMatch(i -> i.status() != Incident.Status.RESOLVED)) {
                return Optional.empty();
            }
            return Optional.of(Duration.between(incidents.get(0).start(),
                    incidents.get(incidents.size() - 1).end().orElseThrow()));
        }

        /** RESOLVED, OPEN, ... of the last incident; "NONE" if nothing failed. */
        public String status() {
            return incidents.isEmpty() ? "NONE" : incidents.get(incidents.size() - 1).status().name();
        }
    }

    /** A full replay: the recorded incident, its model, one result per strategy, and the fidelity check. */
    public record Report(Incident incident, ReplayModel model, List<Result> results, List<String> fidelity) {

        public String format() {
            StringBuilder sb = new StringBuilder();
            Incident i = incident;
            sb.append("replay of ").append(i.id()).append(" (").append(i.workload()).append(", ")
                    .append(i.kind()).append(", ").append(i.cause()).append(", recorded strategy ")
                    .append(i.strategy()).append(")\n");
            sb.append("failure model: ").append(model.describe()).append('\n');
            sb.append("(simulated replay: timings are estimates from the recorded events)\n\n");
            int w = Math.max("STRATEGY".length(), results.stream().mapToInt(r -> label(r).length()).max().orElse(8));
            String fmt = "%-" + w + "s %9s %8s %8s %6s %6s %9s %9s%n";
            sb.append(String.format(Locale.ROOT, fmt, "STRATEGY", "STATUS", "FAILURES", "RESTARTS", "WASTED",
                    "LOOPS", "DOWNTIME", "RECOVERY"));
            sb.append(String.format(Locale.ROOT, fmt, "recorded: " + i.strategy(), i.status(), i.failures(),
                    i.restartAttempts(), "-", i.crashLoopEntries(), Durations.format(i.downtime()),
                    i.recoveryDuration().map(Durations::format).orElse("-")));
            for (Result r : results) {
                sb.append(String.format(Locale.ROOT, fmt, label(r), r.status(), r.failures(), r.restarts(),
                        r.metrics().wastedRestarts(), r.crashLoops(), Durations.format(r.downtime()),
                        r.recovery().map(Durations::format).orElse("-")));
            }
            sb.append("\nSTATUS/RECOVERY: of the replayed incident (RECOVERY = first failure until every failed\n")
                    .append("instance was up again; '-' = not recovered). WASTED: restarts that failed again within\n")
                    .append("the stability window. DOWNTIME: time with fewer ready instances than desired.\n");
            if (!fidelity.isEmpty()) {
                sb.append("\nreplay with the recorded strategy vs. the recording:\n");
                fidelity.forEach(f -> sb.append("  ").append(f).append('\n'));
            }
            return sb.toString();
        }

        private static String label(Result r) {
            return r.original() ? r.strategy() + " (recorded)" : r.strategy();
        }
    }

    private final IncidentManager incidents;
    private final long seed;

    public IncidentReplayEngine(IncidentManager incidents, long seed) {
        this.incidents = incidents;
        this.seed = seed;
    }

    // ------------------------------------------------------------------ model

    /**
     * Extracts the failure model of an incident.
     *
     * @param duration replay length, or null for the default: lead-in + fault + {@link #AFTER_FAULT}
     *                 if the incident recovered; otherwise lead-in + the recorded observation window
     *                 (capped at {@link #MAX_OBSERVED}), so that the downtime of every strategy is
     *                 measured over the same window as the recording (nothing recovers from a fault
     *                 that does not end, so a longer replay would only add downtime)
     */
    public ReplayModel model(Incident inc, Duration duration) {
        Duration startup = inc.startupEstimate();
        Duration lead = startup.plusSeconds(LEAD_IN_SECONDS);
        Duration span = inc.failureSpan();
        boolean persists = inc.status() != Incident.Status.RESOLVED;
        Duration observed = Duration.between(inc.start(), inc.end().orElse(inc.observedUntil()));
        if (observed.compareTo(MAX_OBSERVED) > 0) {
            observed = MAX_OBSERVED;
        }
        Duration length = duration != null ? duration
                : persists ? lead.plus(observed.compareTo(span) > 0 ? observed : span)
                : lead.plus(span).plus(AFTER_FAULT);

        // Uptimes of restarted runs: every failure except each instance's first one.
        List<Duration> uptimes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<String, Instant> firstOf = new LinkedHashMap<>();
        for (Incident.FailurePoint p : inc.failurePoints()) {
            if (seen.add(p.instanceId())) {
                firstOf.put(p.instanceId(), p.at());
            } else {
                p.upFor().ifPresent(uptimes::add);
            }
        }
        uptimes.sort(null);
        Duration uptime = uptimes.isEmpty() ? Duration.ZERO : uptimes.get(uptimes.size() / 2);

        Map<String, String> ids = mapInstances(inc.workload(), inc.desired(), firstOf.keySet());
        Map<String, Duration> first = new LinkedHashMap<>();
        firstOf.forEach((real, at) -> {
            String sim = ids.get(real);
            if (sim != null) {
                first.put(sim, lead.plus(Duration.between(inc.start(), at)));
            }
        });
        Duration faultEnd = persists ? length : lead.plus(span);
        boolean external = inc.cause().equals("chaos") || inc.cause().startsWith("oom");
        List<Kill> kills = new ArrayList<>();
        if (external) {
            for (Incident.FailurePoint p : inc.failurePoints()) {
                String sim = ids.get(p.instanceId());
                if (sim != null) {
                    kills.add(new Kill(sim, lead.plus(Duration.between(inc.start(), p.at()))));
                }
            }
        }
        List<Duration> starts = new ArrayList<>();
        for (Instant at : inc.manualStarts()) {
            starts.add(lead.plus(Duration.between(inc.start(), at)));
        }
        return new ReplayModel(startup, external, kills, first, uptime, faultEnd, persists, length, starts);
    }

    /**
     * Maps recorded instance ids to simulated ones ({@code <workload>-1 .. -desired}): an id that
     * exists in the simulation keeps it; the others take the free ids in order. Instances beyond the
     * desired count are left out.
     */
    static Map<String, String> mapInstances(String workload, int desired, Iterable<String> failed) {
        List<String> free = new ArrayList<>();
        for (int k = 1; k <= Math.max(1, desired); k++) {
            free.add(workload + "-" + k);
        }
        Map<String, String> map = new LinkedHashMap<>();
        List<String> rest = new ArrayList<>();
        for (String id : failed) {
            if (free.remove(id)) {
                map.put(id, id);
            } else {
                rest.add(id);
            }
        }
        for (String id : rest) {
            if (!free.isEmpty()) {
                map.put(id, free.remove(0));
            }
        }
        return map;
    }

    // ------------------------------------------------------------------ replay

    /** Runs one strategy against the model in a fresh simulation. */
    public Result replay(Incident inc, ReplayModel m, String strategy, int[] resources, boolean original) {
        StrategyFactory.validate(strategy);
        int desired = Math.max(1, inc.desired());
        int cpu = resources[0];
        int mem = resources[1];
        // One node big enough for the workload: replay is about restarts, not placement.
        WorkerNode node = new WorkerNode("node-1", Math.max(4000, cpu * desired * 2), Math.max(8192, mem * desired * 2));
        Simulation.Settings settings = Simulation.Settings.defaults().withSeed(seed).withNodes(List.of(node));
        try (Simulation sim = new Simulation(settings)) {
            sim.setExperiment("replay-" + inc.id());
            if (m.externalKills()) {
                int n = m.kills().size();
                for (int k = 0; k < n; k++) {
                    Kill kill = m.kills().get(k);
                    String cause = "chaos: replayed kill " + (k + 1) + "/" + n;
                    sim.engine().scheduleAt(sim.clock().start().plus(kill.at()), () -> sim.kill(kill.instanceId(), cause));
                }
            } else {
                m.firstFailureAt().forEach((id, at) -> sim.runner().defineInstance(id,
                        SimulatedWorkload.service(m.startup(), new FailureModel.Replayed(at, m.uptime(), m.faultEnd()))));
            }
            WorkloadConfig config = WorkloadConfig.builder(inc.workload())
                    .command("replay-of-" + inc.id())
                    .desiredInstances(desired)
                    .resources(new ResourceConfig(cpu, mem))
                    .restartStrategy(strategy)
                    .build();
            sim.deploy(config, SimulatedWorkload.service(m.startup(), FailureModel.none()));
            for (Duration at : m.manualStarts()) {          // a person's start: repeated, like a failure
                sim.engine().scheduleAt(sim.clock().start().plus(at), () -> sim.start(inc.workload()));
            }
            sim.runFor(m.duration());
            List<DomainEvent> events = sim.events().events();
            List<Incident> replayed = incidents.incidents(events, sim.clock().now());
            WorkloadMetrics metrics = sim.workloadMetrics().stream()
                    .filter(x -> x.workload().equals(inc.workload())).findFirst().orElseThrow();
            return new Result(strategy, original, replayed, metrics, events);
        }
    }

    /**
     * Replays the incident with its recorded strategy first, then with each alternative, and checks
     * the first replay against the recording.
     *
     * @param resources {cpu millicores, memory MB} of the workload (from its events)
     * @param duration  replay length, or null for the default
     */
    public Report compare(Incident inc, int[] resources, List<String> alternatives, Duration duration) {
        ReplayModel m = model(inc, duration);
        List<Result> results = new ArrayList<>();
        boolean recordedValid = isValid(inc.strategy());
        if (recordedValid) {
            results.add(replay(inc, m, inc.strategy(), resources, true));
        }
        for (String s : alternatives) {
            if (!s.trim().equals(inc.strategy())) {
                results.add(replay(inc, m, s.trim(), resources, false));
            }
        }
        List<String> fidelity = recordedValid ? fidelity(inc, results.get(0))
                : List.of("recorded strategy '" + inc.strategy() + "' is unknown; no replay with it");
        return new Report(inc, m, results, fidelity);
    }

    private static boolean isValid(String strategy) {
        try {
            StrategyFactory.validate(strategy);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Compares the replay with the recorded strategy against the recording, with tolerances (risk B9):
     * failures and restarts within 1, the same final status, and downtime and recovery time each
     * within 20 % or 2 s.
     */
    static List<String> fidelity(Incident rec, Result replay) {
        List<String> lines = new ArrayList<>();
        lines.add(check("failures", rec.failures(), replay.failures(), Math.abs(rec.failures() - replay.failures()) <= 1));
        lines.add(check("restarts", rec.restartAttempts(), replay.restarts(),
                Math.abs(rec.restartAttempts() - replay.restarts()) <= 1));
        lines.add(check("status", rec.status(), replay.status(), rec.status().name().equals(replay.status())));
        lines.add(check("downtime", Durations.format(rec.downtime()), Durations.format(replay.downtime()),
                close(rec.downtime(), replay.downtime())));
        Optional<Duration> a = rec.recoveryDuration();
        Optional<Duration> b = replay.recovery();
        if (a.isPresent() && b.isPresent()) {
            lines.add(check("recovery", Durations.format(a.get()), Durations.format(b.get()), close(a.get(), b.get())));
        } else {
            lines.add(check("recovery", a.map(Durations::format).orElse("-"), b.map(Durations::format).orElse("-"),
                    a.isEmpty() && b.isEmpty()));
        }
        long ok = lines.stream().filter(l -> l.endsWith("match")).count();
        lines.add(ok == lines.size() ? "the replay reproduces the recording within the tolerances"
                : (lines.size() - ok) + " of " + lines.size() + " checks differ; see the failure model assumptions");
        return lines;
    }

    /** Within 20 % of the recorded value, or within 2 s. */
    private static boolean close(Duration recorded, Duration replayed) {
        long diff = Math.abs(recorded.toMillis() - replayed.toMillis());
        return diff <= Math.max(2000, recorded.toMillis() / 5);
    }

    private static String check(String what, Object recorded, Object replayed, boolean ok) {
        return String.format(Locale.ROOT, "%-9s recorded %-8s replayed %-8s %s", what, recorded, replayed,
                ok ? "match" : "DIFFERENT");
    }
}
