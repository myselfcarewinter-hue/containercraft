package com.containercraft.cli;

import com.containercraft.chaos.ChaosScenario;
import com.containercraft.config.ConfigValidationException;
import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.EvaluationScenario;
import com.containercraft.evaluation.PolicyEvaluator;
import com.containercraft.evaluation.RecommendationEngine;
import com.containercraft.evaluation.Weights;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventLog;
import com.containercraft.incident.IncidentManager;
import com.containercraft.incident.IncidentReplayEngine;
import com.containercraft.incident.IncidentScenario;
import com.containercraft.model.Incident;
import com.containercraft.util.Durations;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Offline evaluation commands (Phase 7). They only read and write files; they never change a running
 * supervisor (decision 1). Applying a recommendation is done in the shell ({@code recommend} +
 * {@code approve}).
 *
 * <pre>
 *   compare --incident ID [--data DIR | --log FILE] [--compare S]... [--duration D] [--report-dir DIR] [--id ID]
 *   compare [simulate options] --scenario SPEC... [--compare S]... [--runs N] [--report-dir DIR] [--id ID]
 *   recommend --report FILE [--weights W] [--current S]
 *   recommend --incident ID [--data DIR | --log FILE] [--compare S]... [--weights W] [--report-dir DIR]
 *   report [--dir DIR]          lists saved reports
 *   report FILE|ID [--dir DIR]  shows one
 * </pre>
 */
public final class EvaluationCli {

    /** Default repetitions of a chaos comparison (spec section 25: "multiple repetitions"). */
    public static final int DEFAULT_RUNS = 5;

    private EvaluationCli() {
    }

    /** Options of these commands; everything else is passed to the simulation options. */
    private static final class Own {
        String incident;
        Path data = Path.of("cc-data");
        Path log;
        Path reportDir = Path.of("reports");
        String id;
        Integer runs;
        Duration duration;
        String weights;
        String current;
        Path reportFile;
        final List<String> compare = new ArrayList<>();
        final List<String> rest = new ArrayList<>();
        final List<String> positional = new ArrayList<>();

        static Own parse(String[] args, boolean passSimulationOptions) {
            Own o = new Own();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if (!a.startsWith("--")) {
                    o.positional.add(a);
                    continue;
                }
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException(a + " needs a value");
                }
                String v = args[++i];
                switch (a) {
                    case "--incident" -> o.incident = v;
                    case "--data" -> o.data = Path.of(v);
                    case "--log" -> o.log = Path.of(v);
                    case "--report-dir", "--dir" -> o.reportDir = Path.of(v);
                    case "--id" -> o.id = v;
                    case "--runs" -> o.runs = Integer.parseInt(v);
                    case "--duration" -> {
                        o.duration = Durations.parse(v);
                        o.rest.add(a);                         // chaos mode uses it too
                        o.rest.add(v);
                    }
                    case "--weights", "--objective" -> o.weights = v;
                    case "--current" -> o.current = v;
                    case "--report" -> o.reportFile = Path.of(v);
                    case "--compare" -> o.compare.add(v);
                    default -> {
                        if (!passSimulationOptions) {
                            throw new IllegalArgumentException("unknown option " + a);
                        }
                        o.rest.add(a);
                        o.rest.add(v);
                    }
                }
            }
            return o;
        }

        Path logFile() {
            return log != null ? log : data.resolve("events.jsonl");
        }
    }

    // ------------------------------------------------------------------ compare

    public static int compare(String[] args, PrintStream out, PrintStream err) {
        try {
            Own o = Own.parse(args, true);
            if (!o.positional.isEmpty()) {
                throw new IllegalArgumentException("unexpected argument " + o.positional.get(0));
            }
            ComparisonReport report = o.incident != null ? incidentReport(o, out) : chaosReport(o, out);
            out.print(report.format());
            List<Path> files = report.write(o.reportDir);
            out.println();
            out.println("[report] written: " + String.join(", ", files.stream().map(Path::toString).toList()));
            out.println("[report] next: recommend --report " + files.get(0));
            return 0;
        } catch (ConfigValidationException e) {
            e.errors().forEach(m -> err.println("compare: " + m));
            return 2;
        } catch (IOException e) {
            err.println("compare: " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException e) {
            err.println("compare: " + e.getMessage());
            return 2;
        }
    }

    /** Chaos mode: the simulated test bed with chaos scenarios, {@code --runs} seeds per strategy. */
    private static ComparisonReport chaosReport(Own own, PrintStream out) {
        SimulationCli.Options o = new SimulationCli.Options("none");
        o.parse(own.rest.toArray(String[]::new), true);
        if (!o.compare.isEmpty()) {
            own.compare.addAll(o.compare);
        }
        if (o.scenarios.isEmpty()) {
            out.println("[compare] no --scenario given: baseline run with background failures '" + o.failure + "' only");
        }
        List<String> strategies = own.compare.isEmpty() ? IncidentReplayEngine.DEFAULT_ALTERNATIVES : own.compare;
        int runs = own.runs != null ? own.runs : DEFAULT_RUNS;
        long chaosSeed = o.chaosSeed != null ? o.chaosSeed : o.seed;
        EvaluationScenario scenario = new ChaosScenario(o.setup(), o.duration, o.scenarios, chaosSeed);
        String id = own.id != null ? own.id
                : ComparisonReport.freeId(own.reportDir, "compare-chaos-seed" + o.seed + "-" + runs + "runs");
        out.printf(Locale.ROOT, "[compare] %d strategies x %d run(s), simulation only (no operating-system process is touched)%n",
                strategies.size(), runs);
        return new PolicyEvaluator().evaluate(scenario, strategies, runs, o.seed, id, Instant.now());
    }

    /** Incident mode: the replay of a recorded incident (one run per strategy: it is deterministic). */
    private static ComparisonReport incidentReport(Own o, PrintStream out) throws IOException {
        if (!o.rest.isEmpty() && !(o.rest.size() == 2 && o.rest.get(0).equals("--duration"))) {
            throw new IllegalArgumentException("simulation option " + o.rest.get(0) + " does not apply to --incident");
        }
        List<DomainEvent> events = readLog(o.logFile());
        Incident inc = findIncident(events, o.incident);
        List<String> strategies = new ArrayList<>();
        strategies.add(inc.strategy());
        strategies.addAll(o.compare.isEmpty() ? IncidentReplayEngine.DEFAULT_ALTERNATIVES : o.compare);
        IncidentScenario scenario = new IncidentScenario(new IncidentReplayEngine(IncidentManager.withDefaults(), 42),
                inc, IncidentManager.resources(events, inc.workload()), o.duration);
        String id = o.id != null ? o.id
                : ComparisonReport.freeId(o.reportDir, "compare-" + inc.workload() + "-" + inc.id().toLowerCase());
        out.println("[compare] replaying " + inc.id() + " under " + strategies.size() + " strategies (simulated)");
        return new PolicyEvaluator().evaluate(scenario, strategies, o.runs != null ? o.runs : 1, 42, id, Instant.now());
    }

    // ------------------------------------------------------------------ recommend

    public static int recommend(String[] args, PrintStream out, PrintStream err) {
        try {
            Own o = Own.parse(args, false);
            Weights weights = o.weights != null ? Weights.parse(o.weights) : Weights.BALANCED;
            ComparisonReport report;
            String current = o.current;
            if (o.reportFile != null) {
                if (o.incident != null) {
                    throw new IllegalArgumentException("give --report or --incident, not both");
                }
                report = ComparisonReport.read(o.reportFile);
            } else if (o.incident != null) {
                report = incidentReport(o, out);
                List<DomainEvent> events = readLog(o.logFile());
                Incident inc = findIncident(events, o.incident);
                if (current == null) {
                    current = IncidentManager.currentStrategy(events, inc.workload()).orElse(null);
                }
                out.print(report.format());
                List<Path> files = report.write(o.reportDir);
                out.println("[report] written: " + String.join(", ", files.stream().map(Path::toString).toList()));
                out.println();
            } else {
                throw new IllegalArgumentException("give --report FILE (from 'compare') or --incident ID");
            }
            RecommendationEngine.Recommendation rec = new RecommendationEngine().recommend(report, weights, current);
            out.print(rec.format());
            out.println();
            out.println("Offline: nothing has been changed. To apply it, use the shell: 'recommend <workload>' then"
                    + " 'approve' (or 'set-strategy <workload> " + rec.recommended() + "').");
            return 0;
        } catch (IOException e) {
            err.println("recommend: " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException e) {
            err.println("recommend: " + e.getMessage());
            return 2;
        }
    }

    // ------------------------------------------------------------------ report

    public static int report(String[] args, PrintStream out, PrintStream err) {
        try {
            Own o = Own.parse(args, false);
            if (o.positional.size() > 1) {
                throw new IllegalArgumentException("usage: report [FILE|ID] [--dir DIR]");
            }
            if (o.positional.isEmpty()) {
                if (!Files.isDirectory(o.reportDir)) {
                    out.println("(no reports in " + o.reportDir + ")");
                    return 0;
                }
                List<Path> files;
                try (Stream<Path> s = Files.list(o.reportDir)) {
                    files = s.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
                }
                if (files.isEmpty()) {
                    out.println("(no reports in " + o.reportDir + ")");
                }
                for (Path f : files) {
                    try {
                        ComparisonReport r = ComparisonReport.read(f);
                        out.printf(Locale.ROOT, "%-48s %-8s %s  %d strategies x %d run(s)  %s%n", r.id(), r.kind(),
                                r.createdAt().truncatedTo(java.time.temporal.ChronoUnit.SECONDS), r.results().size(),
                                r.seeds().size(), r.scenario());
                    } catch (IOException e) {
                        out.printf(Locale.ROOT, "%-48s (%s)%n", f.getFileName(), e.getMessage());
                    }
                }
                return 0;
            }
            String name = o.positional.get(0);
            Path file = Files.exists(Path.of(name)) ? Path.of(name) : o.reportDir.resolve(name + ".json");
            out.print(ComparisonReport.read(file).format());
            return 0;
        } catch (IOException e) {
            err.println("report: " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException e) {
            err.println("report: " + e.getMessage());
            return 2;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static List<DomainEvent> readLog(Path file) throws IOException {
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("no event log at " + file + " (use --data DIR or --log FILE)");
        }
        return EventLog.read(file).stream().map(EventLog.Stored::event).toList();
    }

    private static Incident findIncident(List<DomainEvent> events, String id) {
        Instant now = events.isEmpty() ? Instant.EPOCH : events.get(events.size() - 1).at();
        return IncidentManager.withDefaults().find(events, now, id)
                .orElseThrow(() -> new IllegalArgumentException("no incident '" + id + "' (see 'incidents')"));
    }
}
