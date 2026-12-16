package com.containercraft.simulation;

import com.containercraft.config.ResourceConfig;
import com.containercraft.model.WorkerNode;
import com.containercraft.scheduler.SchedulerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Compares the three schedulers under <b>identical</b> conditions (spec Module F): the same empty
 * nodes and the same list of placement requests, in the same order.
 *
 * <p>Measured per scheduler:
 * <ul>
 *   <li><b>placement success rate</b>: placed / requested;</li>
 *   <li><b>node utilization</b>: mean estimated CPU and memory use of the nodes;</li>
 *   <li><b>load imbalance</b>: standard deviation of node loads, and highest minus lowest load;</li>
 *   <li><b>scheduling time</b>: mean real time per decision, in microseconds. This is the only
 *       real measurement; it varies a little between runs (JIT warm-up, other programs).</li>
 * </ul>
 * Utilization numbers are simulated estimates from resource requests, not hardware measurements.
 */
public final class SchedulerComparison {

    /** One placement request. */
    public record Request(String id, ResourceConfig resources) {
    }

    /** Result for one scheduler. */
    public record Result(String scheduler, int requested, int placed, double successRate,
                         double meanCpuUtilization, double meanMemoryUtilization,
                         double loadImbalance, double loadSpread, double avgSchedulingMicros,
                         List<String> nodes) {
    }

    /** Request sizes to draw from: mostly small and medium, some large. */
    private static final ResourceConfig[] SIZES = {
            new ResourceConfig(250, 256),
            new ResourceConfig(250, 256),
            new ResourceConfig(500, 512),
            new ResourceConfig(500, 1024),
            new ResourceConfig(1000, 1024),
            new ResourceConfig(1500, 3072),
    };

    private SchedulerComparison() {
    }

    /** {@code count} requests with sizes drawn from a fixed menu by a generator seeded with {@code seed}. */
    public static List<Request> randomRequests(int count, long seed) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        SplittableRandom rng = new SplittableRandom(seed);
        List<Request> list = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            list.add(new Request("req-" + i, SIZES[rng.nextInt(SIZES.length)]));
        }
        return list;
    }

    /** Places every request, in order, on empty copies of {@code nodeTemplates} with one scheduler. */
    public static Result run(String scheduler, List<WorkerNode> nodeTemplates, List<Request> requests) {
        Cluster c = new Cluster(nodeTemplates.stream().map(WorkerNode::emptyCopy).toList(),
                SchedulerFactory.create(scheduler));
        for (Request r : requests) {
            c.place(r.id(), r.resources());
        }
        List<WorkerNode> nodes = c.nodes();
        double cpu = nodes.stream().mapToDouble(WorkerNode::cpuUtilization).average().orElse(0);
        double mem = nodes.stream().mapToDouble(WorkerNode::memoryUtilization).average().orElse(0);
        double max = nodes.stream().mapToDouble(WorkerNode::load).max().orElse(0);
        double min = nodes.stream().mapToDouble(WorkerNode::load).min().orElse(0);
        double micros = c.attempts() == 0 ? 0 : c.schedulingNanos() / 1000.0 / c.attempts();
        return new Result(c.scheduler().name(), requests.size(), (int) c.placed(), c.successRate(),
                cpu, mem, c.loadImbalance(), max - min, micros,
                nodes.stream().map(WorkerNode::toString).toList());
    }

    /** {@link #run} for every scheduler in {@link SchedulerFactory#NAMES}. */
    public static List<Result> compareAll(List<WorkerNode> nodeTemplates, List<Request> requests) {
        return SchedulerFactory.NAMES.stream().map(s -> run(s, nodeTemplates, requests)).toList();
    }

    /** Text table for the CLI. */
    public static String format(List<Result> results) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.ROOT, "%-13s %8s %9s %8s %8s %10s %8s %10s%n",
                "SCHEDULER", "PLACED", "SUCCESS", "CPU-USE", "MEM-USE", "IMBALANCE", "SPREAD", "TIME/DEC"));
        for (Result r : results) {
            b.append(String.format(Locale.ROOT, "%-13s %4d/%-3d %8.1f%% %7.1f%% %7.1f%% %10.3f %7.1f%% %8.2fus%n",
                    r.scheduler(), r.placed(), r.requested(), r.successRate() * 100,
                    r.meanCpuUtilization() * 100, r.meanMemoryUtilization() * 100,
                    r.loadImbalance(), r.loadSpread() * 100, r.avgSchedulingMicros()));
        }
        b.append("CPU-USE/MEM-USE: mean estimated node use. IMBALANCE: std dev of node load. SPREAD: highest minus\n");
        b.append("lowest node load. TIME/DEC: real time per scheduling decision (varies between runs).\n");
        b.append("All CPU/memory figures are simulated estimates from resource requests, not hardware measurements.\n");
        for (Result r : results) {
            b.append(r.scheduler()).append(':').append(System.lineSeparator());
            r.nodes().forEach(n -> b.append("  ").append(n).append(System.lineSeparator()));
        }
        return b.toString();
    }
}
