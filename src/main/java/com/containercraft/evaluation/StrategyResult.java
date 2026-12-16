package com.containercraft.evaluation;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The combined result of one strategy over all runs of an evaluation. Immutable.
 *
 * <p>How the runs are combined (definitions used in the reports):
 * <ul>
 *   <li>means (downtime, availability, failures, restarts, wasted restarts, crash-loop entries,
 *       injected failures) are averages over the runs;</li>
 *   <li>MTTR and median recovery time are computed over <b>all</b> recovery times of all runs
 *       together, so a run with many recoveries weighs more than a run with one;</li>
 *   <li>recovery success rate = all recoveries within the window ÷ all decided episodes of all runs;
 *       empty if no run had a decided episode.</li>
 * </ul>
 */
public record StrategyResult(String strategy, List<RunMetrics> runs) {

    public StrategyResult {
        if (runs.isEmpty()) {
            throw new IllegalArgumentException("a strategy result needs at least one run");
        }
        runs = List.copyOf(runs);
    }

    public Duration meanDowntime() {
        return Duration.ofMillis(Math.round(runs.stream().mapToLong(r -> r.downtime().toMillis()).average().orElse(0)));
    }

    public Duration minDowntime() {
        return runs.stream().map(RunMetrics::downtime).min(Duration::compareTo).orElseThrow();
    }

    public Duration maxDowntime() {
        return runs.stream().map(RunMetrics::downtime).max(Duration::compareTo).orElseThrow();
    }

    public double meanAvailability() {
        return runs.stream().mapToDouble(RunMetrics::availability).average().orElse(1.0);
    }

    public double meanFailures() {
        return runs.stream().mapToInt(RunMetrics::failures).average().orElse(0);
    }

    public double meanRestarts() {
        return runs.stream().mapToInt(RunMetrics::restarts).average().orElse(0);
    }

    public double meanWastedRestarts() {
        return runs.stream().mapToInt(RunMetrics::wastedRestarts).average().orElse(0);
    }

    public double meanCrashLoopEntries() {
        return runs.stream().mapToInt(RunMetrics::crashLoopEntries).average().orElse(0);
    }

    public double meanInjected() {
        return runs.stream().mapToInt(RunMetrics::injected).average().orElse(0);
    }

    /** All recovery times of all runs, sorted. */
    public List<Duration> recoveries() {
        List<Duration> all = new ArrayList<>();
        runs.forEach(r -> all.addAll(r.recoveries()));
        all.sort(null);
        return all;
    }

    public Optional<Duration> mttr() {
        List<Duration> all = recoveries();
        return all.isEmpty() ? Optional.empty()
                : Optional.of(Duration.ofMillis(Math.round(all.stream().mapToLong(Duration::toMillis).average().orElse(0))));
    }

    public Optional<Duration> medianRecovery() {
        List<Duration> all = recoveries();
        if (all.isEmpty()) {
            return Optional.empty();
        }
        int k = all.size();
        return Optional.of(k % 2 == 1 ? all.get(k / 2)
                : Duration.ofMillis((all.get(k / 2 - 1).toMillis() + all.get(k / 2).toMillis()) / 2));
    }

    public Optional<Double> recoverySuccessRate() {
        int inWindow = runs.stream().mapToInt(RunMetrics::recoveredInWindow).sum();
        int decided = runs.stream().mapToInt(r -> r.recoveries().size() + r.unrecovered()).sum();
        return decided == 0 ? Optional.empty() : Optional.of((double) inWindow / decided);
    }
}
