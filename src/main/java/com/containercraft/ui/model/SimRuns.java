package com.containercraft.ui.model;

import com.containercraft.chaos.ChaosExperiment;
import com.containercraft.chaos.ChaosInjection;
import com.containercraft.chaos.ChaosInjector;
import com.containercraft.chaos.FailureScenario;
import com.containercraft.config.ResourceConfig;
import com.containercraft.control.WorkloadView;
import com.containercraft.evaluation.NodeMetrics;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import com.containercraft.model.WorkerNode;
import com.containercraft.simulation.Simulation;
import com.containercraft.simulation.SimulationSetup;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.stream.Collectors;

/**
 * The simulation runs behind Chaos Lab and Nodes, without JavaFX (unit-tested). A run happens entirely
 * on the calling thread (the simulation engine allows only its creating thread) and returns plain
 * records, so the page can show them on the FX thread afterwards. Long runs are cut into steps of
 * virtual time: after each step the progress is reported and a cancel request is honoured.
 *
 * <p>Every CPU/memory figure here is a simulated estimate, never a measurement.
 */
public final class SimRuns {

    private SimRuns() {
    }

    /** Steps a run is cut into (for progress and cancel). */
    static final int STEPS = 20;

    /**
     * One simulated node at the end of a run.
     *
     * @param usedCpu    assigned CPU (millicores) at the end, including background load
     * @param instances  instance ids placed on it at the end
     * @param metrics    load over the whole run (mean, peak, share of time overloaded)
     */
    public record NodeState(String id, int cpuCapacity, int memoryCapacity, int usedCpu, int usedMemory,
                            boolean overloaded, List<String> instances, NodeMetrics metrics) {

        public double cpuShare() {
            return cpuCapacity == 0 ? 0 : (double) usedCpu / cpuCapacity;
        }

        public double memoryShare() {
            return memoryCapacity == 0 ? 0 : (double) usedMemory / memoryCapacity;
        }
    }

    /** What a cluster run produced. */
    public record ClusterRun(List<NodeState> nodes, double meanImbalance, long placed, long rejected,
                             List<WorkloadMetrics> workloads) {
    }

    /** What a chaos experiment produced. */
    public record ChaosRun(String strategy, List<ChaosInjection> injections, List<WorkloadMetrics> workloads,
                           ClusterRun cluster) {

        /** Crashes the injector caused (it can only hit running instances, so this differs per strategy). */
        public long injectedCrashes() {
            return injections.stream().filter(i -> i.detail().startsWith("killed") || i.detail().startsWith("oom")).count();
        }
    }

    /** Runs the test bed with background failures only and reports where everything ran (Nodes page). */
    public static ClusterRun cluster(SimulationSetup setup, String strategy, Duration duration,
                                     DoubleConsumer progress, BooleanSupplier cancelled) {
        try (Simulation sim = setup.build(strategy, 0)) {
            sim.events().setEnabled(false);
            run(sim, duration, progress, cancelled);
            return snapshot(sim);
        }
    }

    /** Runs a chaos experiment in the simulation (Chaos Lab). Nothing real is touched. */
    public static ChaosRun chaos(SimulationSetup setup, String strategy, Duration duration, List<String> scenarios,
                                 long chaosSeed, DoubleConsumer progress, BooleanSupplier cancelled) {
        List<FailureScenario> parsed = scenarios.stream().map(FailureScenario::parse).toList();
        ChaosExperiment exp = new ChaosExperiment("lab-" + chaosSeed, chaosSeed, duration, parsed);
        try (Simulation sim = setup.build(strategy, 0)) {
            sim.events().setEnabled(false);
            sim.setExperiment(exp.id());
            ChaosInjector injector = new ChaosInjector(sim, exp.seed());
            injector.scheduleAll(exp);
            run(sim, duration, progress, cancelled);
            return new ChaosRun(strategy, List.copyOf(injector.injections()), sim.workloadMetrics(), snapshot(sim));
        }
    }

    private static void run(Simulation sim, Duration duration, DoubleConsumer progress, BooleanSupplier cancelled) {
        Duration step = duration.dividedBy(STEPS);
        Duration done = Duration.ZERO;
        for (int k = 0; k < STEPS; k++) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException("cancelled");
            }
            Duration next = k == STEPS - 1 ? duration.minus(done) : step;
            sim.runFor(next);
            done = done.plus(next);
            progress.accept((k + 1) / (double) STEPS);
        }
    }

    private static ClusterRun snapshot(Simulation sim) {
        Map<String, NodeMetrics> m = sim.metrics().nodes().stream()
                .collect(Collectors.toMap(NodeMetrics::node, x -> x, (a, b) -> b));
        List<NodeState> nodes = new ArrayList<>();
        for (WorkerNode n : sim.cluster().nodes()) {
            nodes.add(new NodeState(n.id(), n.cpuCapacity(), n.memoryCapacity(), n.usedCpu(), n.usedMemory(),
                    n.isOverloaded(), List.copyOf(new TreeMap<>(n.assigned()).keySet()), m.get(n.id())));
        }
        return new ClusterRun(nodes, sim.metrics().meanLoadImbalance(), sim.cluster().placed(),
                sim.cluster().rejections(), sim.workloadMetrics());
    }

    // ------------------------------------------------------------------ scheduler comparison

    /**
     * Places the same random requests with every scheduler on the default mix of nodes, for {@code runs}
     * seeds ({@code seed}, {@code seed+1}, ...), like {@code compare-schedulers --runs}. Not saved.
     */
    public static com.containercraft.evaluation.SchedulingReport schedulers(int nodeCount, int requests, long seed,
                                                                          int runs, String id) {
        List<WorkerNode> nodeList = Simulation.defaultNodes(nodeCount);
        int cpuCap = nodeList.stream().mapToInt(WorkerNode::cpuCapacity).sum();
        int memCap = nodeList.stream().mapToInt(WorkerNode::memoryCapacity).sum();
        List<com.containercraft.evaluation.SchedulingReport.Row> rows = new ArrayList<>();
        for (int k = 0; k < runs; k++) {
            long s = seed + k;
            var reqs = com.containercraft.simulation.SchedulerComparison.randomRequests(requests, s);
            for (var r : com.containercraft.simulation.SchedulerComparison.compareAll(nodeList, reqs)) {
                rows.add(com.containercraft.evaluation.SchedulingReport.Row.of(s, r));
            }
        }
        Map<String, String> config = new java.util.LinkedHashMap<>();
        config.put("nodes", nodeCount + " (default mix of sizes; cpu " + cpuCap + "m, mem " + memCap + "MB in total)");
        config.put("requests", requests + " random requests per run");
        config.put("seeds", runs == 1 ? Long.toString(seed) : seed + ".." + (seed + runs - 1));
        return new com.containercraft.evaluation.SchedulingReport(id, java.time.Instant.now(), config, rows);
    }

    // ------------------------------------------------------------------ the real "local" node

    /**
     * The one logical node of real mode (decision 3): how many instances run on this computer and how
     * much CPU and memory their workloads declared. Declared sizes are not measured and not enforced.
     */
    public record LocalNode(int runningInstances, int declaredCpu, int declaredMemory, int workloads) {
    }

    public static LocalNode local(List<WorkloadView> views) {
        int running = 0;
        int cpu = 0;
        int mem = 0;
        for (WorkloadView v : views) {
            ResourceConfig r = v.config().resources();
            for (InstanceView i : v.instances()) {
                if (i.state() == LifecycleState.RUNNING || i.state() == LifecycleState.UNHEALTHY) {
                    running++;
                    cpu += r.cpuMillicores();
                    mem += r.memoryMb();
                }
            }
        }
        return new LocalNode(running, cpu, mem, views.size());
    }
}
