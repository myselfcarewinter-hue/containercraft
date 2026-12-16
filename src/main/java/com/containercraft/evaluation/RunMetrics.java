package com.containercraft.evaluation;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The measured result of one run of one strategy (one seed). Immutable. For a run with several
 * workloads, the counts and times are added up over all of them.
 *
 * @param seed              the seed of this run
 * @param observed          observation time (summed over workloads)
 * @param downtime          time with fewer ready instances than desired (summed over workloads)
 * @param failures          failures
 * @param restarts          automatic restarts
 * @param wastedRestarts    restarts that failed again before staying up for the stability window
 * @param crashLoopEntries  entries into CRASH_LOOP
 * @param recoveries        every recovery time, sorted
 * @param recoveredInWindow recoveries within the recovery window (5 min)
 * @param unrecovered       failure episodes (or incidents) that did not recover in time
 * @param injected          failures caused by chaos in this run (0 if not applicable)
 */
public record RunMetrics(long seed, Duration observed, Duration downtime, int failures, int restarts,
                         int wastedRestarts, int crashLoopEntries, List<Duration> recoveries,
                         int recoveredInWindow, int unrecovered, int injected) {

    /**
     * Times are kept to the millisecond, the resolution of the report files, so a report read back from
     * its file equals the one that was written (real-time durations carry nanoseconds).
     */
    public RunMetrics {
        observed = observed.truncatedTo(ChronoUnit.MILLIS);
        downtime = downtime.truncatedTo(ChronoUnit.MILLIS);
        List<Duration> sorted = new ArrayList<>();
        recoveries.forEach(d -> sorted.add(d.truncatedTo(ChronoUnit.MILLIS)));
        sorted.sort(null);
        recoveries = List.copyOf(sorted);
    }

    /** Adds up the metrics of every workload in a run. */
    public static RunMetrics of(long seed, List<WorkloadMetrics> workloads, int injected) {
        Duration observed = Duration.ZERO;
        Duration downtime = Duration.ZERO;
        int failures = 0;
        int restarts = 0;
        int wasted = 0;
        int loops = 0;
        int inWindow = 0;
        int unrecovered = 0;
        List<Duration> rec = new ArrayList<>();
        for (WorkloadMetrics m : workloads) {
            observed = observed.plus(m.observed());
            downtime = downtime.plus(m.downtime());
            failures += m.failures();
            restarts += m.restarts();
            wasted += m.wastedRestarts();
            loops += m.crashLoopEntries();
            inWindow += m.recoveredInWindow();
            unrecovered += m.unrecovered();
            rec.addAll(m.recoveryTimes());
        }
        return new RunMetrics(seed, observed, downtime, failures, restarts, wasted, loops, rec, inWindow,
                unrecovered, injected);
    }

    /** recoveredInWindow / (recoveries + unrecovered); empty if nothing was decided. */
    public Optional<Double> successRate() {
        int decided = recoveries.size() + unrecovered;
        return decided == 0 ? Optional.empty() : Optional.of((double) recoveredInWindow / decided);
    }

    public double availability() {
        return observed.isZero() ? 1.0 : 1.0 - (double) downtime.toMillis() / observed.toMillis();
    }
}
