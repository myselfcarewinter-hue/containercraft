package com.containercraft.ui.model;

import com.containercraft.control.WorkloadView;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The numbers on the Dashboard, computed from one snapshot of the service ({@code list()} and
 * {@code metrics(null)}). Pure and immutable: no JavaFX, no service calls, so it is unit-tested.
 *
 * @param workloads     deployed workloads
 * @param stopped       workloads the user stopped
 * @param desired       desired instances of the workloads that are not stopped
 * @param up            instances in RUNNING
 * @param busy          instances starting, restarting or waiting to restart
 * @param problems      instances in FAILED, CRASH_LOOP or UNHEALTHY
 * @param restarts      automatic restarts since the app opened the folder (all workloads)
 * @param downtime      summed downtime of the running (not stopped) workloads since the app opened the folder
 * @param availability  mean availability of the running (not stopped) workloads; empty if none
 * @param attention     instances that need a person, worst first
 */
public record FleetSummary(int workloads, int stopped, int desired, int up, int busy, int problems, int restarts,
                           Duration downtime, Optional<Double> availability, List<Attention> attention) {

    /** One instance that needs attention. */
    public record Attention(String workload, String instanceId, LifecycleState state, String detail) {
    }

    public static final FleetSummary EMPTY = new FleetSummary(0, 0, 0, 0, 0, 0, 0, Duration.ZERO,
            Optional.empty(), List.of());

    public FleetSummary {
        attention = List.copyOf(attention);
    }

    public static FleetSummary of(List<WorkloadView> views, List<WorkloadMetrics> metrics) {
        Map<String, WorkloadMetrics> byName = metrics.stream()
                .collect(Collectors.toMap(WorkloadMetrics::workload, Function.identity(), (a, b) -> b));
        int stopped = 0;
        int desired = 0;
        int up = 0;
        int busy = 0;
        int problems = 0;
        List<Attention> attention = new ArrayList<>();
        List<Double> avail = new ArrayList<>();
        Duration downtime = Duration.ZERO;
        for (WorkloadView v : views) {
            if (v.stopped()) {
                stopped++;   // stopped by hand: its time down is not downtime (found by hand-testing)
            } else {
                desired += v.config().desiredInstances();
                WorkloadMetrics m = byName.get(v.name());
                if (m != null && !m.observed().isZero()) {
                    avail.add(m.availability());
                    downtime = downtime.plus(m.downtime());
                }
            }
            for (InstanceView i : v.instances()) {
                switch (i.state()) {
                    case RUNNING -> up++;
                    case PENDING, STARTING, RESTARTING, BACKOFF -> busy++;
                    case FAILED, CRASH_LOOP, UNHEALTHY -> {
                        problems++;
                        attention.add(new Attention(v.name(), i.instanceId(), i.state(), detail(i)));
                    }
                    default -> {
                    }
                }
            }
        }
        attention.sort(Comparator.comparingInt((Attention a) -> severity(a.state())).reversed()
                .thenComparing(Attention::instanceId));
        int restarts = metrics.stream().mapToInt(WorkloadMetrics::restarts).sum();
        Optional<Double> availability = avail.isEmpty() ? Optional.empty()
                : Optional.of(avail.stream().mapToDouble(Double::doubleValue).average().orElse(0));
        return new FleetSummary(views.size(), stopped, desired, up, busy, problems, restarts, downtime,
                availability, attention);
    }

    /** True if every desired instance is running and nothing needs attention. */
    public boolean healthy() {
        return problems == 0 && up >= desired;
    }

    private static int severity(LifecycleState s) {
        return switch (s) {
            case CRASH_LOOP -> 3;
            case FAILED -> 2;
            case UNHEALTHY -> 1;
            default -> 0;
        };
    }

    private static String detail(InstanceView i) {
        return switch (i.state()) {
            // i.restarts() counts every restart of the instance, also earlier crash loops, so it is not
            // "the number the strategy gave up after" (the Dashboard said 10 for attempts=5).
            case CRASH_LOOP -> "Restart strategy gave up" + exit(i) + "; " + i.restarts() + " restart"
                    + (i.restarts() == 1 ? "" : "s") + " in total. Start it again when fixed.";
            case FAILED -> "Process failed" + exit(i) + (i.lastError() != null ? ": " + i.lastError() : "") + ".";
            case UNHEALTHY -> "Running, but the health check fails.";
            default -> "";
        };
    }

    private static String exit(InstanceView i) {
        return i.lastExitCode() == null ? "" : " (last exit code " + i.lastExitCode() + ")";
    }
}
