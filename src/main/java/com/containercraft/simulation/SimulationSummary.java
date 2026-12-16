package com.containercraft.simulation;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What happened in one simulation run, as plain numbers. Immutable.
 *
 * <p>All CPU/memory figures are <b>simulated estimates</b> from resource requests. Only
 * {@code realMillis} is a real measurement: how long the Java code took to run the simulation.
 * Availability, downtime and MTTR are not computed here; they belong to the MetricsCollector
 * (Phase 5).
 *
 * @param simulated          virtual time covered
 * @param realMillis         real (wall-clock) time the run took, in milliseconds
 * @param events             discrete events processed by the engine
 * @param failures           transitions into FAILED (crashes, kills and failed launches)
 * @param normalExits        transitions into EXITED (exit code 0)
 * @param restarts           automatic restarts carried out by the RecoveryManager
 * @param crashLoops         transitions into CRASH_LOOP (strategy gave up or is waiting)
 * @param placementAttempts  times the scheduler was asked for a node
 * @param placementRejections times no node could take the instance
 * @param finalStates        number of instances per state at the end
 * @param nodes              one line per node at the end (estimated usage)
 * @param meanNodeLoad       mean node load at the end, 0.0 to 1.0
 * @param loadImbalance      standard deviation of node loads at the end
 * @param droppedTimelineEntries lifecycle changes not kept because the timeline limit was reached
 */
public record SimulationSummary(long seed,
                                String scheduler,
                                Duration simulated,
                                long realMillis,
                                long events,
                                int workloads,
                                int instances,
                                long failures,
                                long normalExits,
                                long restarts,
                                long crashLoops,
                                long placementAttempts,
                                long placementRejections,
                                Map<LifecycleState, Integer> finalStates,
                                List<String> nodes,
                                double meanNodeLoad,
                                double loadImbalance,
                                long droppedTimelineEntries) {

    public SimulationSummary {
        finalStates = Map.copyOf(finalStates);
        nodes = List.copyOf(nodes);
    }

    /** Multi-line text report for the CLI. */
    public String format() {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "simulated time   %s (virtual), real time %d ms, %d events%n",
                Durations.format(simulated), realMillis, events));
        b.append(String.format(Locale.ROOT, "seed %d, scheduler %s, %d workloads, %d instances%n",
                seed, scheduler, workloads, instances));
        b.append(String.format(Locale.ROOT, "failures %d, normal exits %d, automatic restarts %d, crash-loop entries %d%n",
                failures, normalExits, restarts, crashLoops));
        b.append(String.format(Locale.ROOT, "placements: %d attempts, %d rejected (no node had room)%n",
                placementAttempts, placementRejections));
        b.append("final states:");
        finalStates.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> b.append(' ').append(e.getKey()).append('=').append(e.getValue()));
        b.append(System.lineSeparator());
        b.append("nodes (simulated estimates, not real hardware):").append(System.lineSeparator());
        nodes.forEach(n -> b.append("  ").append(n).append(System.lineSeparator()));
        b.append(String.format(Locale.ROOT, "mean node load %.1f%%, load imbalance (std dev) %.3f%n",
                meanNodeLoad * 100, loadImbalance));
        if (droppedTimelineEntries > 0) {
            b.append(droppedTimelineEntries).append(" timeline entries not kept (limit reached)")
                    .append(System.lineSeparator());
        }
        return b.toString();
    }
}
