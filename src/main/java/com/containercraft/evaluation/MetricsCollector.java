package com.containercraft.evaluation;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.WorkerNode;
import com.containercraft.process.InstanceListener;
import com.containercraft.runner.RunHandle;
import com.containercraft.util.TimeProvider;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.containercraft.lifecycle.LifecycleState.*;

/**
 * Measures how well workloads are kept running (spec Module K metrics, collected in Phase 5).
 *
 * <p>It is an {@link InstanceListener}: it only <em>watches</em> lifecycle changes, so it works the
 * same for real processes and for the simulation, and it never changes anything.
 *
 * <h2>Definitions (finalized from docs/00-SPEC-REVIEW.md, section C)</h2>
 * <ul>
 *   <li><b>Up instance</b>: in state RUNNING <em>and</em> ready (startup time over). UNHEALTHY, BACKOFF,
 *       RESTARTING, CRASH_LOOP, FAILED, STOPPED ... are not up. A real process is ready when it starts.</li>
 *   <li><b>Downtime</b> of a workload: total time in the observation window during which fewer
 *       instances are up than the workload's desired count (the desired count at report time).
 *       Running with fewer instances than desired (degraded) counts as downtime. The observation
 *       window of a workload starts at its first lifecycle change (normally its deploy).
 *       <b>Stopped by hand is not downtime</b> (changed 2026-12-15, student's decision): while every
 *       instance of the workload is stopped (STOPPING/STOPPED), observation is paused. That time counts
 *       neither as downtime nor as observed time. Availability = 1 - downtime / observed time.</li>
 *   <li><b>Failure</b>: a change into FAILED (crash, kill, failed launch).</li>
 *   <li><b>Restart</b>: a change into RESTARTING (an automatic restart).</li>
 *   <li><b>Wasted restart</b>: a restart whose run never stays up for the <em>stability window</em>
 *       (default 30 s) before it fails again, or that fails to launch. A restarted run that is still
 *       up but younger than the window is not judged yet.</li>
 *   <li><b>Crash-loop entry</b>: a change into CRASH_LOOP.</li>
 *   <li><b>Failure episode</b> (per instance): starts at the first failure (or UNHEALTHY) while no
 *       episode is open; further failures belong to the same episode. It <em>ends with recovery</em>
 *       when the instance becomes up and then stays up for the stability window. Recovery time =
 *       from the episode start to the start of that stable up period. A manual stop abandons the
 *       episode (not counted).</li>
 *   <li><b>MTTR</b>: mean recovery time over recovered episodes. Also the median.</li>
 *   <li><b>Recovery success rate</b>: episodes recovered within the <em>recovery window</em>
 *       (default 5 min) / episodes that are decided (recovered, or open longer than the window).
 *       Episodes still open and younger than the window are "pending" and left out.</li>
 * </ul>
 *
 * <h2>Ordering</h2>
 * Listeners can be called in a different order than the changes happened (in real mode a process
 * that dies at once reports FAILED before its RUNNING notification arrives). So the collector does
 * not trust the arrival order: on every notification it reads the instance's own history, which is
 * in true order, and applies every change after the last one it applied. A report does the same
 * catch-up first, because a change is visible on the instance a moment before its notification
 * arrives; so a report always matches the instance states at the time it is made.
 *
 * <p>Thread-safe: all public methods are {@code synchronized}. It takes an instance lock (to read
 * history and handle) only while holding its own lock, and the ProcessManager never calls listeners
 * while holding an instance lock, so there is no lock-order deadlock.
 */
public final class MetricsCollector implements InstanceListener {

    /**
     * @param stabilityWindow how long a run must stay up to count as stable (default 30 s)
     * @param recoveryWindow  an episode recovered within this time counts as a success (default 5 min)
     */
    public record Settings(Duration stabilityWindow, Duration recoveryWindow) {
        public static final Settings DEFAULT = new Settings(Duration.ofSeconds(30), Duration.ofMinutes(5));

        public Settings {
            if (stabilityWindow == null || stabilityWindow.isNegative() || stabilityWindow.isZero()
                    || recoveryWindow == null || recoveryWindow.isNegative() || recoveryWindow.isZero()) {
                throw new IllegalArgumentException("windows must be > 0");
            }
        }
    }

    /** Everything counted for one workload. */
    private static final class Counts {
        int failures;
        int restarts;
        int wasted;
        int crashLoops;
        int episodes;
        int abandoned;
        Instant firstSeen;                // first lifecycle change of the workload: its window starts here
        final List<Duration> recoveries = new ArrayList<>();
    }

    /** What the collector remembers about one instance. */
    private static final class Track {
        final ProcessInstance instance;
        final String workload;
        StateChange lastApplied;
        Instant upStart;                  // set while RUNNING (may be in the future: not ready yet)
        boolean runIsRestart;             // the current run was started by an automatic restart
        Duration runLongestUp = Duration.ZERO;
        Instant episodeStart;             // open failure episode, or null
        final List<Instant[]> ups = new ArrayList<>();
        Instant activeStart;              // not stopped by hand since then (null = stopped / not seen)
        final List<Instant[]> actives = new ArrayList<>();   // closed periods when it was not stopped

        Track(ProcessInstance instance) {
            this.instance = instance;
            this.workload = instance.workloadName();
        }
    }

    private final TimeProvider time;
    private final Settings settings;
    private final Instant observeStart;
    private final Map<String, Track> tracks = new LinkedHashMap<>();
    private final Map<String, Counts> counts = new TreeMap<>();
    private final Map<String, NodeAcc> nodeStats = new LinkedHashMap<>();
    private long nodeSamples;
    private double imbalanceSum;

    public MetricsCollector(TimeProvider time, Settings settings) {
        this.time = Objects.requireNonNull(time);
        this.settings = Objects.requireNonNull(settings);
        this.observeStart = time.now();
    }

    public Settings settings() {
        return settings;
    }

    public Instant observeStart() {
        return observeStart;
    }

    // ------------------------------------------------------------------ collecting

    @Override
    public synchronized void onStateChanged(ProcessInstance inst, StateChange change) {
        Track t = tracks.computeIfAbsent(inst.instanceId(), id -> new Track(inst));
        catchUp(t);
    }

    /** Applies every change in the instance's history after the last one applied, in true order. */
    private void catchUp(Track t) {
        List<StateChange> history = t.instance.history();
        int from = indexAfterLastApplied(history, t.lastApplied);
        for (int i = from; i < history.size(); i++) {
            apply(t.instance, t, history.get(i));
            t.lastApplied = history.get(i);
        }
    }

    private static int indexAfterLastApplied(List<StateChange> history, StateChange last) {
        if (last == null) {
            return 0;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i) == last) {
                return i + 1;
            }
        }
        // The last applied change has dropped out of the (capped) history: continue after its time.
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).at().isAfter(last.at())) {
                return i;
            }
        }
        return history.size();
    }

    private void apply(ProcessInstance inst, Track t, StateChange c) {
        Counts n = counts.computeIfAbsent(t.workload, k -> new Counts());
        Instant at = c.at();
        if (n.firstSeen == null || at.isBefore(n.firstSeen)) {
            n.firstSeen = at;
        }
        LifecycleState from = c.from();
        if (from == RUNNING && t.upStart != null) {
            closeUp(t, n, at);
        }
        boolean stopped = c.to() == STOPPING || c.to() == STOPPED;
        if (stopped && t.activeStart != null) {
            if (at.isAfter(t.activeStart)) {
                t.actives.add(new Instant[]{t.activeStart, at});
            }
            t.activeStart = null;
        } else if (!stopped && t.activeStart == null) {
            t.activeStart = at;                                // deployed, or started again by hand
        }
        switch (c.to()) {
            case RUNNING -> {
                Instant ready = at;
                if (from != UNHEALTHY) {                       // a new run (not a health recovery)
                    t.runIsRestart = from == RESTARTING;
                    t.runLongestUp = Duration.ZERO;
                    // Only trust the handle if it already existed at this change (not a newer run's).
                    Instant r = inst.handle().filter(h -> !h.startedAt().isAfter(at))
                            .map(RunHandle::readyAt).orElse(at);
                    ready = r.isAfter(at) ? r : at;
                }
                t.upStart = ready;
            }
            case RESTARTING -> n.restarts++;
            case FAILED -> {
                n.failures++;
                boolean wasted = from == RESTARTING      // the restart did not even launch
                        || (t.runIsRestart && (from == RUNNING || from == UNHEALTHY)
                            && t.runLongestUp.compareTo(settings.stabilityWindow()) < 0);
                if (wasted) {
                    n.wasted++;
                }
                t.runIsRestart = false;
                openEpisode(t, n, at);
            }
            case UNHEALTHY -> openEpisode(t, n, at);
            case CRASH_LOOP -> n.crashLoops++;
            case STOPPING, STOPPED -> {
                t.runIsRestart = false;                        // a run stopped by hand is not judged
                if (t.episodeStart != null) {
                    n.abandoned++;
                    t.episodeStart = null;
                }
            }
            case EXITED -> t.runIsRestart = false;            // finished normally: not a wasted restart
            default -> { }
        }
    }

    private static void openEpisode(Track t, Counts n, Instant at) {
        if (t.episodeStart == null) {
            t.episodeStart = at;
            n.episodes++;
        }
    }

    /** Ends the current up period at {@code end}. */
    private void closeUp(Track t, Counts n, Instant end) {
        Instant start = t.upStart;
        t.upStart = null;
        if (!end.isAfter(start)) {
            return;                                            // left RUNNING before it was ready
        }
        t.ups.add(new Instant[]{start, end});
        Duration d = Duration.between(start, end);
        if (d.compareTo(t.runLongestUp) > 0) {
            t.runLongestUp = d;
        }
        resolveIfStable(t, n, start, d);
    }

    /** An up period of length {@code d} starting at {@code start} ends an open episode if it is long enough. */
    private void resolveIfStable(Track t, Counts n, Instant start, Duration d) {
        if (t.episodeStart != null && d.compareTo(settings.stabilityWindow()) >= 0 && !start.isBefore(t.episodeStart)) {
            n.recoveries.add(Duration.between(t.episodeStart, start));
            t.episodeStart = null;
        }
    }

    /**
     * Records the current estimated load of every node (simulation only). Called at a fixed virtual
     * interval, so averages over samples are time averages.
     */
    public synchronized void sampleNodes(List<WorkerNode> nodes) {
        nodeSamples++;
        double sum = 0;
        for (WorkerNode node : nodes) {
            NodeAcc a = nodeStats.computeIfAbsent(node.id(), k -> new NodeAcc());
            double load = node.load();
            a.samples++;
            a.loadSum += load;
            a.cpuSum += node.cpuUtilization();
            a.memSum += node.memoryUtilization();
            a.peak = Math.max(a.peak, load);
            if (node.isOverloaded()) {
                a.overloaded++;
            }
            sum += load;
        }
        double mean = nodes.isEmpty() ? 0 : sum / nodes.size();
        double var = 0;
        for (WorkerNode node : nodes) {
            var += (node.load() - mean) * (node.load() - mean);
        }
        imbalanceSum += nodes.isEmpty() ? 0 : Math.sqrt(var / nodes.size());
    }

    private static final class NodeAcc {
        long samples;
        long overloaded;
        double loadSum;
        double cpuSum;
        double memSum;
        double peak;
    }

    // ------------------------------------------------------------------ reporting

    /** Names of every workload seen so far, sorted. */
    public synchronized List<String> workloads() {
        return List.copyOf(new TreeSet<>(counts.keySet()));
    }

    /**
     * Metrics of one workload from the start of observation until now.
     *
     * @param desired the number of instances that should be up (normally the workload's desired count)
     */
    public synchronized WorkloadMetrics workload(String name, int desired) {
        List<Track> mine = tracks.values().stream().filter(t -> t.workload.equals(name)).toList();
        mine.forEach(this::catchUp);  // a change may be visible on the instance before its notification arrives
        Instant now = time.now();     // read after catching up, so no applied change lies in the future
        Counts n = counts.computeIfAbsent(name, k -> new Counts());
        List<Instant[]> intervals = new ArrayList<>();
        List<Instant[]> actives = new ArrayList<>();
        int pending = 0;
        int unrecovered = 0;
        for (Track t : mine) {
            intervals.addAll(t.ups);
            actives.addAll(t.actives);
            if (t.activeStart != null && now.isAfter(t.activeStart)) {
                actives.add(new Instant[]{t.activeStart, now});
            }
            if (t.upStart != null && now.isAfter(t.upStart)) {
                Duration d = Duration.between(t.upStart, now);
                resolveIfStable(t, n, t.upStart, d);           // an open up period may already be stable
                intervals.add(new Instant[]{t.upStart, now});
            }
            if (t.episodeStart != null) {
                if (Duration.between(t.episodeStart, now).compareTo(settings.recoveryWindow()) > 0) {
                    unrecovered++;
                } else {
                    pending++;
                }
            }
        }
        // A workload is observed from its first lifecycle change (or from the collector's start, if later).
        Instant from = n.firstSeen != null && n.firstSeen.isAfter(observeStart) ? n.firstSeen : observeStart;
        if (from.isAfter(now)) {
            from = now;
        }
        // Time stopped by hand = no instance active. While stopped nothing is up, so all of it was in the
        // sweep's downtime: take it out of both downtime and observed time.
        Duration paused = downtime(actives, 1, from, now);
        Duration observed = Duration.between(from, now).minus(paused);
        Duration downtime = downtime(intervals, desired, from, now).minus(desired > 0 ? paused : Duration.ZERO);
        if (downtime.isNegative()) {
            downtime = Duration.ZERO;
        }
        List<Duration> rec = n.recoveries.stream().sorted().toList();
        int inWindow = (int) rec.stream().filter(d -> d.compareTo(settings.recoveryWindow()) <= 0).count();
        Optional<Duration> mttr = rec.isEmpty() ? Optional.empty()
                : Optional.of(Duration.ofMillis(Math.round(rec.stream().mapToLong(Duration::toMillis).average().orElse(0))));
        Optional<Duration> median = rec.isEmpty() ? Optional.empty() : Optional.of(median(rec));
        int decided = rec.size() + unrecovered;
        Optional<Double> success = decided == 0 ? Optional.empty() : Optional.of((double) inWindow / decided);
        double availability = observed.isZero() ? 1.0 : 1.0 - (double) downtime.toMillis() / observed.toMillis();
        return new WorkloadMetrics(name, desired, observed, downtime, availability, n.failures, n.restarts,
                n.wasted, n.crashLoops, n.episodes, rec.size(), inWindow, unrecovered, pending, n.abandoned,
                mttr, median, success, rec);
    }

    private static Duration median(List<Duration> sorted) {
        int k = sorted.size();
        if (k % 2 == 1) {
            return sorted.get(k / 2);
        }
        return Duration.ofMillis((sorted.get(k / 2 - 1).toMillis() + sorted.get(k / 2).toMillis()) / 2);
    }

    /**
     * Time within [from, to] during which fewer than {@code desired} of the given up intervals overlap.
     * Sweep line: sort all interval starts (+1) and ends (-1), walk through them in time order.
     */
    public static Duration downtime(List<Instant[]> ups, int desired, Instant from, Instant to) {
        if (desired <= 0 || !to.isAfter(from)) {
            return Duration.ZERO;
        }
        List<Object[]> events = new ArrayList<>();
        for (Instant[] u : ups) {
            Instant s = u[0].isBefore(from) ? from : u[0];
            Instant e = u[1].isAfter(to) ? to : u[1];
            if (e.isAfter(s)) {
                events.add(new Object[]{s, +1});
                events.add(new Object[]{e, -1});
            }
        }
        events.sort(Comparator.comparing((Object[] ev) -> (Instant) ev[0]));
        long downMillis = 0;
        int up = 0;
        Instant prev = from;
        for (Object[] ev : events) {
            Instant at = (Instant) ev[0];
            if (up < desired) {
                downMillis += Duration.between(prev, at).toMillis();
            }
            up += (Integer) ev[1];
            prev = at;
        }
        if (up < desired) {
            downMillis += Duration.between(prev, to).toMillis();
        }
        return Duration.ofMillis(downMillis);
    }

    /** Time-averaged node figures from {@link #sampleNodes} (empty in real mode). */
    public synchronized List<NodeMetrics> nodes() {
        List<NodeMetrics> list = new ArrayList<>();
        nodeStats.forEach((id, a) -> list.add(new NodeMetrics(id, a.samples, a.loadSum / a.samples,
                a.cpuSum / a.samples, a.memSum / a.samples, a.peak, (double) a.overloaded / a.samples)));
        return list;
    }

    /** Mean over node samples of the load imbalance (standard deviation of node loads). */
    public synchronized double meanLoadImbalance() {
        return nodeSamples == 0 ? 0 : imbalanceSum / nodeSamples;
    }
}
