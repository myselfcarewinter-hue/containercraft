package com.containercraft.ui.model;

import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.SchedulingReport;
import com.containercraft.evaluation.StrategyResult;
import com.containercraft.util.Durations;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;
import java.util.stream.Stream;

/**
 * What the Reports page (and the Chaos Lab / Nodes results) show about saved reports, without JavaFX
 * (unit-tested): the list of report files, the metrics table of a strategy comparison, and the bar
 * charts of a scheduler comparison. Every number comes from the report file; nothing is invented, and
 * a metric that does not apply is "-", never 0.
 */
public final class ReportModel {

    private ReportModel() {
    }

    // ------------------------------------------------------------------ the list

    /** What a report file is. */
    public enum Kind { STRATEGIES, SCHEDULERS, UNREADABLE }

    /**
     * One report file.
     *
     * @param title    the report id, or the file name if it cannot be read
     * @param summary  one line: what was compared (or why it cannot be read)
     */
    public record Entry(Path file, Kind kind, String title, Instant created, String summary) {
    }

    /** The {@code *.json} reports in {@code dir}, newest first; unreadable files are listed with the reason. */
    public static List<Entry> list(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".json")).toList();
        }
        List<Entry> out = new ArrayList<>();
        for (Path f : files) {
            out.add(read(f));
        }
        out.sort(Comparator.comparing(Entry::created).reversed().thenComparing(e -> e.file().getFileName().toString()));
        return out;
    }

    /** Reads one file's list entry. */
    public static Entry read(Path f) {
        try {
            if (SchedulingReport.isSchedulingReport(f)) {
                SchedulingReport r = SchedulingReport.read(f);
                long seeds = r.rows().stream().map(SchedulingReport.Row::seed).distinct().count();
                return new Entry(f, Kind.SCHEDULERS, r.id(), r.createdAt(),
                        r.schedulers().size() + " schedulers x " + seeds + " seed(s)");
            }
            ComparisonReport r = ComparisonReport.read(f);
            return new Entry(f, Kind.STRATEGIES, r.id(), r.createdAt(), r.results().size() + " strategies x "
                    + r.seeds().size() + " run(s), " + kindLabel(r.kind()) + ": " + r.scenario());
        } catch (IOException | RuntimeException e) {
            return new Entry(f, Kind.UNREADABLE, f.getFileName().toString(), Instant.EPOCH,
                    "cannot be read: " + e.getMessage());
        }
    }

    /** "chaos" -> "chaos experiment", "incident" -> "incident replay". */
    public static String kindLabel(String kind) {
        return switch (kind) {
            case "chaos" -> "chaos experiment";
            case "incident" -> "incident replay";
            default -> kind;
        };
    }

    // ------------------------------------------------------------------ a strategy comparison

    /** One strategy's means over the runs, formatted. */
    public record StrategyRow(String strategy, String downtime, String availability, String failures, String restarts,
                              String wasted, String crashLoops, String mttr, String success) {
    }

    public static List<StrategyRow> rows(ComparisonReport report) {
        List<StrategyRow> out = new ArrayList<>();
        for (StrategyResult r : report.results()) {
            out.add(new StrategyRow(r.strategy(), Durations.format(r.meanDowntime()),
                    String.format(Locale.ROOT, "%.1f%%", r.meanAvailability() * 100),
                    one(r.meanFailures()), one(r.meanRestarts()), one(r.meanWastedRestarts()), one(r.meanCrashLoopEntries()),
                    r.mttr().map(Durations::format).orElse("-"),
                    r.recoverySuccessRate().map(v -> String.format(Locale.ROOT, "%.0f%%", v * 100)).orElse("-")));
        }
        return out;
    }

    private static String one(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    // ------------------------------------------------------------------ a scheduler comparison

    /**
     * The bar charts of a scheduler comparison: means over the seeds, the best scheduler per metric
     * highlighted (higher or lower is better, depending on the metric).
     */
    public static List<PolicyCharts.Chart> schedulingCharts(SchedulingReport r) {
        List<PolicyCharts.Chart> out = new ArrayList<>();
        out.add(chart(r, "Placement success", "Requests placed on a node; higher is better", true,
                SchedulingReport.Row::placementSuccessRate, v -> pct(v)));
        out.add(chart(r, "Mean CPU use", "Higher = nodes used more fully (simulated estimate)", true,
                SchedulingReport.Row::meanCpuUtilization, v -> pct(v)));
        out.add(chart(r, "Mean memory use", "Higher = nodes used more fully (simulated estimate)", true,
                SchedulingReport.Row::meanMemoryUtilization, v -> pct(v)));
        out.add(chart(r, "Load imbalance", "Spread of load between nodes; lower is better", false,
                SchedulingReport.Row::loadImbalance, v -> String.format(Locale.ROOT, "%.2f", v)));
        return out;
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.0f%%", v * 100);
    }

    private static PolicyCharts.Chart chart(SchedulingReport r, String title, String hint, boolean higherIsBetter,
                                            ToDoubleFunction<SchedulingReport.Row> metric,
                                            java.util.function.DoubleFunction<String> format) {
        List<String> names = r.schedulers();
        double[] means = names.stream().mapToDouble(s -> r.stats(s, metric)[0]).toArray();
        double best = higherIsBetter ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        for (double m : means) {
            best = higherIsBetter ? Math.max(best, m) : Math.min(best, m);
        }
        List<PolicyCharts.Bar> bars = new ArrayList<>();
        boolean marked = false;
        for (int i = 0; i < names.size(); i++) {
            boolean isBest = !marked && means[i] == best;
            marked |= isBest;
            bars.add(new PolicyCharts.Bar(names.get(i), means[i], format.apply(means[i]), true, isBest, false));
        }
        return new PolicyCharts.Chart(title, hint, bars);
    }
}
