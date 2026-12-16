package com.containercraft.evaluation;

import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Metrics of one workload over one observation window. Immutable. See {@link MetricsCollector} for
 * the exact definition of every field.
 *
 * @param observed            length of the observation window
 * @param downtime            time with fewer up instances than desired
 * @param availability        1 - downtime / observed, from 0.0 to 1.0
 * @param failures            changes into FAILED
 * @param restarts            automatic restarts (changes into RESTARTING)
 * @param wastedRestarts      restarts whose run failed before staying up for the stability window
 * @param crashLoopEntries    changes into CRASH_LOOP
 * @param episodes            failure episodes started
 * @param recovered           episodes ended by a stable recovery (any duration)
 * @param recoveredInWindow   episodes recovered within the recovery window
 * @param unrecovered         episodes still open after the recovery window
 * @param pending             episodes still open, younger than the recovery window
 * @param abandoned           episodes ended by a manual stop
 * @param mttr                mean recovery time; empty if nothing recovered
 * @param medianRecovery      median recovery time; empty if nothing recovered
 * @param recoverySuccessRate recoveredInWindow / (recovered + unrecovered); empty if none decided
 * @param recoveryTimes       every recovery time, sorted (Phase 7: lets several runs be combined
 *                            into one exact median)
 */
public record WorkloadMetrics(String workload,
                              int desired,
                              Duration observed,
                              Duration downtime,
                              double availability,
                              int failures,
                              int restarts,
                              int wastedRestarts,
                              int crashLoopEntries,
                              int episodes,
                              int recovered,
                              int recoveredInWindow,
                              int unrecovered,
                              int pending,
                              int abandoned,
                              Optional<Duration> mttr,
                              Optional<Duration> medianRecovery,
                              Optional<Double> recoverySuccessRate,
                              List<Duration> recoveryTimes) {

    public WorkloadMetrics {
        recoveryTimes = List.copyOf(recoveryTimes);
    }

    /** Column headings matching {@link #row()}. */
    public static String header() {
        return String.format(Locale.ROOT, "%-14s %9s %8s %8s %8s %7s %6s %8s %8s %9s %5s",
                "WORKLOAD", "DOWNTIME", "AVAIL", "FAILURES", "RESTARTS", "WASTED", "LOOPS",
                "MTTR", "MEDIAN", "RECOVERED", "OPEN");
    }

    /** One table row. "-" means "not applicable" (for example no recovery yet). */
    public String row() {
        String rate = recoverySuccessRate.map(r -> String.format(Locale.ROOT, "%.0f%%", r * 100)).orElse("-");
        return String.format(Locale.ROOT, "%-14s %9s %7.2f%% %8d %8d %7d %6d %8s %8s %4s %4s %5d",
                workload, Durations.format(downtime), availability * 100, failures, restarts, wastedRestarts,
                crashLoopEntries, mttr.map(Durations::format).orElse("-"),
                medianRecovery.map(Durations::format).orElse("-"),
                recovered + "/" + (recovered + unrecovered), rate, pending);
    }

    /** A table for several workloads, with a short legend. */
    public static String table(List<WorkloadMetrics> rows) {
        StringBuilder b = new StringBuilder(header()).append(System.lineSeparator());
        rows.forEach(r -> b.append(r.row()).append(System.lineSeparator()));
        b.append("DOWNTIME: time with fewer ready instances than desired. WASTED: restarts that failed again\n");
        b.append("before staying up for the stability window. LOOPS: crash-loop entries. MTTR/MEDIAN: time from\n");
        b.append("first failure to a stable recovery. RECOVERED: recovered/decided episodes, % within the window.\n");
        b.append("OPEN: episodes not decided yet (no stable recovery and younger than the recovery window).\n");
        return b.toString();
    }
}
