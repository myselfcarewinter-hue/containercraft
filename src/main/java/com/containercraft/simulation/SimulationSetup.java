package com.containercraft.simulation;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.model.WorkerNode;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything needed to build the standard simulated test bed: nodes, workloads {@code svc-1..svc-N}
 * with {@code instances} each, their behaviour, and the seed. Used by the {@code simulate} and
 * {@code chaos} commands and by the Phase 7 policy evaluator, so all of them build exactly the same
 * simulation for the same settings.
 *
 * @param seed      seed of the simulation and of the workload sizes
 * @param nodes     number of nodes
 * @param nodeCpu   CPU capacity of every node in millicores, or 0 for the default mix of node sizes
 * @param nodeMem   memory capacity of every node in MB, or 0 for the default mix
 * @param scheduler scheduler name (round-robin, least-loaded, bin-packing)
 * @param workloads number of workloads
 * @param instances desired instances per workload
 * @param failure   background failure model in text form, e.g. {@code none}, {@code random:mttf=2m}
 * @param startup   startup time of every run
 */
public record SimulationSetup(long seed, int nodes, int nodeCpu, int nodeMem, String scheduler,
                              int workloads, int instances, String failure, Duration startup) {

    public SimulationSetup {
        if (nodes <= 0 || workloads <= 0 || instances <= 0 || nodeCpu < 0 || nodeMem < 0) {
            throw new IllegalArgumentException("nodes, workloads and instances must be > 0");
        }
        FailureModel.parse(failure);                           // validate early
    }

    public SimulationSetup withSeed(long s) {
        return new SimulationSetup(s, nodes, nodeCpu, nodeMem, scheduler, workloads, instances, failure, startup);
    }

    public List<WorkerNode> nodeList() {
        List<WorkerNode> list = Simulation.defaultNodes(nodes);
        if (nodeCpu > 0 || nodeMem > 0) {                      // same size for every node
            list = list.stream().map(n -> new WorkerNode(n.id(),
                    nodeCpu > 0 ? nodeCpu : n.cpuCapacity(), nodeMem > 0 ? nodeMem : n.memoryCapacity())).toList();
        }
        return list;
    }

    /** A fresh simulation with workloads svc-1..svc-N deployed under {@code restartStrategy}. */
    public Simulation build(String restartStrategy, int timelineLimit) {
        SimulatedWorkload behaviour = SimulatedWorkload.service(startup, FailureModel.parse(failure));
        Simulation.Settings settings = Simulation.Settings.defaults().withSeed(seed)
                .withNodes(nodeList()).withScheduler(scheduler).withTimelineLimit(timelineLimit);
        List<SchedulerComparison.Request> sizes = SchedulerComparison.randomRequests(workloads, seed);
        Simulation sim = new Simulation(settings);
        try {
            for (int w = 1; w <= workloads; w++) {
                WorkloadConfig cfg = WorkloadConfig.builder("svc-" + w).command("simulated")
                        .desiredInstances(instances).resources(sizes.get(w - 1).resources())
                        .restartStrategy(restartStrategy).build();
                sim.deploy(cfg, behaviour);
            }
        } catch (RuntimeException e) {
            sim.close();
            throw e;
        }
        return sim;
    }

    /** The settings as text, for experiment reports ("record configuration details", spec section 25). */
    public Map<String, String> describe() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("nodes", nodes + (nodeCpu > 0 || nodeMem > 0
                ? " (cpu " + nodeCpu + "m, mem " + nodeMem + "MB each)" : " (default mix of sizes)"));
        m.put("scheduler", scheduler);
        m.put("workloads", workloads + " x " + instances + " instances");
        m.put("background failures", failure);
        m.put("startup", Durations.format(startup));
        return m;
    }
}
