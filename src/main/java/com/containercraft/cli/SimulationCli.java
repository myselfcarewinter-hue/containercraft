package com.containercraft.cli;

import com.containercraft.chaos.ChaosExperiment;
import com.containercraft.chaos.ChaosInjection;
import com.containercraft.chaos.ChaosInjector;
import com.containercraft.chaos.FailureScenario;
import com.containercraft.config.ConfigValidationException;
import com.containercraft.evaluation.NodeMetrics;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.events.EventType;
import com.containercraft.model.InstanceView;
import com.containercraft.simulation.FailureModel;
import com.containercraft.simulation.SchedulerComparison;
import com.containercraft.simulation.Simulation;
import com.containercraft.simulation.SimulationSetup;
import com.containercraft.util.Durations;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The offline simulation commands (decision 1: one-shot commands for offline tasks; they need no
 * supervising shell because nothing real is started):
 *
 * <pre>
 * containercraft simulate [common options] [--failure random:mttf=2m] [--timeline 25]
 * containercraft chaos    [common options] [--failure none] --scenario SPEC [--scenario SPEC]...
 *                         [--chaos-seed N] [--compare STRATEGY]... [--injections 30]
 * containercraft compare-schedulers [--nodes 4] [--requests 12] [--seed N]
 *
 * common options: [--seed N] [--duration 10m] [--nodes 4] [--node-cpu M] [--node-mem MB]
 *                 [--scheduler least-loaded] [--workloads 3] [--instances 2]
 *                 [--strategy backoff] [--startup 2s]
 * </pre>
 *
 * Both build workloads svc-1..svc-N (CPU/memory requests drawn from the seed) and run them on
 * virtual time with the real recovery code. The same options always print the same results (only
 * the "real time" figure changes).
 */
public final class SimulationCli {

    private SimulationCli() {
    }

    /** Options shared by {@code simulate} and {@code chaos}, with their defaults. */
    static final class Options {
        long seed = 42;
        Duration duration = Duration.ofMinutes(10);
        int nodes = 4;
        int nodeCpu;                                           // 0 = default mix of large and small nodes
        int nodeMem;
        String scheduler = "least-loaded";
        int workloads = 3;
        int instances = 2;
        String strategy = "backoff";
        String failure;
        Duration startup = Duration.ofSeconds(2);
        int timelineLines = 25;
        // chaos only
        final List<String> scenarios = new ArrayList<>();
        final List<String> compare = new ArrayList<>();
        Long chaosSeed;
        int injectionLines = 30;
        Path saveEvents;                                       // Phase 6: write the events to a log file

        Options(String defaultFailure) {
            this.failure = defaultFailure;
        }

        void parse(String[] args, boolean chaos) {
            for (int i = 0; i < args.length; i++) {
                String opt = args[i];
                String v = value(args, i++);
                switch (opt) {
                    case "--seed" -> seed = Long.parseLong(v);
                    case "--duration" -> duration = Durations.parse(v);
                    case "--nodes" -> nodes = positive(opt, v);
                    case "--node-cpu" -> nodeCpu = positive(opt, v);
                    case "--node-mem" -> nodeMem = positive(opt, v);
                    case "--scheduler" -> scheduler = v;
                    case "--workloads" -> workloads = positive(opt, v);
                    case "--instances" -> instances = positive(opt, v);
                    case "--strategy" -> strategy = v;
                    case "--failure" -> failure = v;
                    case "--startup" -> startup = Durations.parse(v);
                    case "--timeline" -> timelineLines = Integer.parseInt(v);
                    case "--save-events" -> saveEvents = Path.of(v);
                    default -> {
                        if (!chaos) {
                            throw new IllegalArgumentException("unknown option " + opt);
                        }
                        switch (opt) {
                            case "--scenario" -> scenarios.add(v);
                            case "--compare" -> compare.add(v);
                            case "--chaos-seed" -> chaosSeed = Long.parseLong(v);
                            case "--injections" -> injectionLines = Integer.parseInt(v);
                            default -> throw new IllegalArgumentException("unknown option " + opt);
                        }
                    }
                }
            }
        }

        /** The simulated test bed these options describe (shared with the Phase 7 evaluator). */
        SimulationSetup setup() {
            return new SimulationSetup(seed, nodes, nodeCpu, nodeMem, scheduler, workloads, instances, failure, startup);
        }

        /** A fresh simulation with workloads svc-1..svc-N deployed under {@code restartStrategy}. */
        Simulation build(String restartStrategy, int timelineLimit) {
            return setup().build(restartStrategy, timelineLimit);
        }
    }

    // ------------------------------------------------------------------ simulate

    /** {@code simulate ...}. Returns the process exit code. */
    public static int simulate(String[] args, PrintStream out, PrintStream err) {
        Options o = new Options("random:mttf=2m");
        try {
            o.parse(args, false);
            FailureModel model = FailureModel.parse(o.failure);
            // Keep every entry for small runs; for large runs keep only what is printed (saves memory).
            int keep = (long) o.workloads * o.instances <= 1000 ? 100_000 : Math.max(o.timelineLines, 0);
            try (Simulation sim = o.build(o.strategy, keep)) {
                sim.events().setEnabled(keep > o.timelineLines || o.saveEvents != null);
                out.printf(Locale.ROOT, "[simulation] %d workloads x %d instances, failure %s, startup %s, strategy %s%n",
                        o.workloads, o.instances, model.describe(), Durations.format(o.startup), o.strategy);
                out.println("[simulation] virtual time; CPU/memory are simulated estimates, not measurements");
                sim.runFor(o.duration);
                printTimeline(sim, o.timelineLines, out);
                out.println();
                out.print(sim.summary().format());
                List<InstanceView> views = sim.instances();
                if (views.size() <= 40) {
                    out.println();
                    out.printf("%-12s %-11s %5s %8s  %s%n", "INSTANCE", "STATE", "RUNS", "RESTARTS", "STRATEGY");
                    for (InstanceView v : views) {
                        out.printf("%-12s %-11s %5d %8d  %s%n", v.instanceId(), v.state(), v.runs(), v.restarts(),
                                v.strategyState());
                    }
                }
                if (sim.registry().all().size() <= 20) {
                    out.println();
                    out.print(WorkloadMetrics.table(sim.workloadMetrics()));
                }
                saveEvents(sim, o, out);
            }
            return 0;
        } catch (ConfigValidationException e) {
            e.errors().forEach(m -> err.println("simulate: " + m));
            return 2;
        } catch (IllegalArgumentException e) {
            err.println("simulate: " + e.getMessage());
            return 2;
        }
    }

    /** {@code --save-events FILE}: writes the simulation's events as an event log (Phase 6). */
    private static void saveEvents(Simulation sim, Options o, PrintStream out) {
        if (o.saveEvents == null) {
            return;
        }
        try {
            // Without this marker, a reader would only know the run up to its last lifecycle change.
            sim.publish(EventType.SIMULATION_ENDED, "*", null, Map.of("reason", "end of simulation"));
            sim.events().writeTo(o.saveEvents);
            out.println();
            out.printf(Locale.ROOT, "[events] %d events written to %s (read with: incidents --log %s)%n",
                    sim.events().size(), o.saveEvents, o.saveEvents);
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot save events: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ chaos

    /** {@code chaos ...}: a chaos experiment in the simulation. Returns the process exit code. */
    public static int chaos(String[] args, PrintStream out, PrintStream err) {
        Options o = new Options("none");
        try {
            o.parse(args, true);
            List<FailureScenario> scenarios = o.scenarios.stream().map(FailureScenario::parse).toList();
            long chaosSeed = o.chaosSeed != null ? o.chaosSeed : o.seed;
            ChaosExperiment exp = new ChaosExperiment("chaos-" + chaosSeed, chaosSeed, o.duration, scenarios);
            FailureModel.parse(o.failure);                     // validate before printing anything

            out.printf(Locale.ROOT, "[chaos] experiment %s: %d scenario(s), chaos seed %d, duration %s (virtual)%n",
                    exp.id(), scenarios.size(), exp.seed(), Durations.format(exp.duration()));
            out.printf(Locale.ROOT, "[chaos] %d workloads x %d instances, background failures %s, startup %s, seed %d%n",
                    o.workloads, o.instances, o.failure, Durations.format(o.startup), o.seed);
            o.scenarios.forEach(s -> out.println("[chaos]   scenario " + s));
            if (scenarios.isEmpty()) {
                out.println("[chaos]   (no scenarios: baseline run)");
            }
            out.println("[chaos] simulation only: no operating-system process is touched");

            if (o.compare.isEmpty()) {
                try (Simulation sim = o.build(o.strategy, 100_000)) {
                    sim.setExperiment(exp.id());
                    ChaosInjector chaos = new ChaosInjector(sim, exp.seed());
                    chaos.scheduleAll(exp);
                    sim.runFor(exp.duration());
                    out.println();
                    out.println("strategy " + o.strategy);
                    printInjections(chaos.injections(), o.injectionLines, out);
                    out.println();
                    out.print(WorkloadMetrics.table(sim.workloadMetrics()));
                    out.println();
                    out.print(NodeMetrics.table(sim.metrics().nodes(), sim.metrics().meanLoadImbalance()));
                    saveEvents(sim, o, out);
                }
            } else {
                if (o.saveEvents != null) {
                    throw new IllegalArgumentException("--save-events works without --compare only (one run, one log)");
                }
                // Same workloads, same seeds, same scenarios; only the restart strategy differs.
                out.println();
                int width = Math.max(8, o.compare.stream().mapToInt(String::length).max().orElse(8));
                String rowFormat = "%-" + width + "s %s %10s%n";
                out.printf(Locale.ROOT, rowFormat, "STRATEGY", WorkloadMetrics.header(), "INJECTED");
                for (String strategy : o.compare) {
                    try (Simulation sim = o.build(strategy, 0)) {
                        sim.setExperiment(exp.id());
                        ChaosInjector chaos = new ChaosInjector(sim, exp.seed());
                        chaos.scheduleAll(exp);
                        sim.runFor(exp.duration());
                        long injected = chaos.injections().stream().filter(i -> i.detail().startsWith("killed")
                                || i.detail().startsWith("oom")).count();
                        for (WorkloadMetrics m : sim.workloadMetrics()) {
                            out.printf(Locale.ROOT, rowFormat, strategy, m.row(), injected);
                        }
                    }
                }
                out.println("INJECTED: crashes the injector caused (it can only hit instances that are running,");
                out.println("so this differs between strategies). Other columns: see 'chaos' without --compare.");
            }
            return 0;
        } catch (ConfigValidationException e) {
            e.errors().forEach(m -> err.println("chaos: " + m));
            return 2;
        } catch (IllegalArgumentException e) {
            err.println("chaos: " + e.getMessage());
            return 2;
        }
    }

    private static void printInjections(List<ChaosInjection> list, int lines, PrintStream out) {
        out.println("injections (" + list.size() + " in total, time since start):");
        for (ChaosInjection i : list.subList(0, Math.min(Math.max(lines, 0), list.size()))) {
            out.printf(Locale.ROOT, "  %s  %-16s %-10s %s%n", clock(i.at()), i.scenario(), i.target(), i.detail());
        }
        if (list.size() > lines) {
            out.println("  ... " + (list.size() - lines) + " more");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void printTimeline(Simulation sim, int lines, PrintStream out) {
        List<Simulation.TimelineEntry> t = sim.timeline();
        if (lines <= 0) {
            return;
        }
        out.println();
        out.println("timeline (first " + Math.min(lines, t.size()) + " lifecycle changes, time since start):");
        for (Simulation.TimelineEntry e : t.subList(0, Math.min(lines, t.size()))) {
            out.printf(Locale.ROOT, "  %s  %-10s %-10s -> %-10s %s%s%n", clock(e.at()), e.instanceId(),
                    e.from(), e.to(), e.reason(), e.node().isEmpty() ? "" : " [" + e.node() + "]");
        }
        long total = t.size() + sim.summary().droppedTimelineEntries();
        if (total > lines) {
            out.println("  ... " + (total - lines) + " more");
        }
    }

    /** Virtual time since start as {@code +HH:MM:SS.mmm}. */
    static String clock(Duration d) {
        long ms = d.toMillis();
        return String.format(Locale.ROOT, "+%02d:%02d:%02d.%03d",
                ms / 3_600_000, (ms / 60_000) % 60, (ms / 1000) % 60, ms % 1000);
    }

    /** {@code compare-schedulers ...}. Returns the process exit code. */
    public static int compareSchedulers(String[] args, PrintStream out, PrintStream err) {
        int nodes = 4;
        int requests = 12;
        long seed = 42;
        int runs = 1;
        java.nio.file.Path reportDir = null;
        String id = null;
        try {
            for (int i = 0; i < args.length; i++) {
                String opt = args[i];
                String v = value(args, i++);
                switch (opt) {
                    case "--nodes" -> nodes = positive(opt, v);
                    case "--requests" -> requests = positive(opt, v);
                    case "--seed" -> seed = Long.parseLong(v);
                    case "--runs" -> runs = positive(opt, v);
                    case "--report-dir" -> reportDir = java.nio.file.Path.of(v);
                    case "--id" -> id = v;
                    default -> throw new IllegalArgumentException("unknown option " + opt);
                }
            }
        } catch (IllegalArgumentException e) {
            err.println("compare-schedulers: " + e.getMessage());
            return 2;
        }
        var nodeList = Simulation.defaultNodes(nodes);
        int cpuCap = nodeList.stream().mapToInt(n -> n.cpuCapacity()).sum();
        int memCap = nodeList.stream().mapToInt(n -> n.memoryCapacity()).sum();
        List<com.containercraft.evaluation.SchedulingReport.Row> rows = new java.util.ArrayList<>();
        for (int k = 0; k < runs; k++) {
            long s = seed + k;                                 // run k: the next seed, the same for every scheduler
            var reqs = SchedulerComparison.randomRequests(requests, s);
            int cpu = reqs.stream().mapToInt(r -> r.resources().cpuMillicores()).sum();
            int mem = reqs.stream().mapToInt(r -> r.resources().memoryMb()).sum();
            List<SchedulerComparison.Result> results = SchedulerComparison.compareAll(nodeList, reqs);
            results.forEach(r -> rows.add(com.containercraft.evaluation.SchedulingReport.Row.of(s, r)));
            if (runs == 1) {
                out.printf(Locale.ROOT, "[compare-schedulers] %d nodes (cpu %dm, mem %dMB in total), %d requests "
                        + "(cpu %dm, mem %dMB in total), seed %d%n", nodes, cpuCap, memCap, requests, cpu, mem, s);
                out.print(SchedulerComparison.format(results));
            }
        }
        java.util.Map<String, String> config = new java.util.LinkedHashMap<>();
        config.put("nodes", nodes + " (default mix of sizes; cpu " + cpuCap + "m, mem " + memCap + "MB in total)");
        config.put("requests", requests + " random requests per run");
        config.put("seeds", runs == 1 ? Long.toString(seed) : seed + ".." + (seed + runs - 1));
        String reportId = id != null ? id : "schedulers-" + nodes + "nodes-" + requests + "req-seed" + seed
                + (runs > 1 ? "-" + runs + "runs" : "");
        if (reportDir != null && id == null) {
            reportId = com.containercraft.evaluation.ComparisonReport.freeId(reportDir, reportId);
        }
        var report = new com.containercraft.evaluation.SchedulingReport(reportId, java.time.Instant.now(), config, rows);
        if (runs > 1) {
            out.printf(Locale.ROOT, "[compare-schedulers] %d nodes (cpu %dm, mem %dMB in total), %d requests per run, "
                    + "seeds %s%n", nodes, cpuCap, memCap, requests, config.get("seeds"));
            out.print(report.format());
        }
        if (reportDir != null) {
            try {
                var files = report.write(reportDir);
                out.println("[report] written: " + String.join(", ", files.stream().map(Object::toString).toList()));
            } catch (IOException e) {
                err.println("compare-schedulers: " + e.getMessage());
                return 1;
            }
        }
        return 0;
    }

    private static String value(String[] args, int i) {
        if (i + 1 >= args.length) {
            throw new IllegalArgumentException(args[i] + " needs a value");
        }
        return args[i + 1];
    }

    private static int positive(String opt, String v) {
        int n;
        try {
            n = Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(opt + " needs a whole number, got '" + v + "'");
        }
        if (n < 1) {
            throw new IllegalArgumentException(opt + " must be at least 1");
        }
        return n;
    }
}
