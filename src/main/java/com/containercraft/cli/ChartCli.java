package com.containercraft.cli;

import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.RunMetrics;
import com.containercraft.evaluation.SchedulingReport;
import com.containercraft.evaluation.StrategyResult;
import com.containercraft.evaluation.SvgChart;
import com.containercraft.util.Durations;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/**
 * {@code chart <report.json> [--out DIR]} (Phase 8): turns a saved report into SVG bar charts, one per
 * metric. Offline; reads the report, writes {@code <id>-<metric>.svg} into {@code DIR} (default: a
 * {@code charts} folder next to the report). Every chart is computed from the report file only, so it
 * can be regenerated at any time and never contains values that were not measured.
 */
public final class ChartCli {

    private ChartCli() {
    }

    public static int chart(String[] args, PrintStream out, PrintStream err) {
        try {
            Path report = null;
            Path outDir = null;
            for (int i = 0; i < args.length; i++) {
                if (args[i].equals("--out")) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("--out needs a directory");
                    }
                    outDir = Path.of(args[++i]);
                } else if (args[i].startsWith("--")) {
                    throw new IllegalArgumentException("unknown option " + args[i]);
                } else if (report == null) {
                    report = Path.of(args[i]);
                } else {
                    throw new IllegalArgumentException("give one report file");
                }
            }
            if (report == null) {
                throw new IllegalArgumentException("usage: chart <report.json> [--out DIR]");
            }
            if (!Files.exists(report)) {
                throw new IllegalArgumentException("no such file: " + report);
            }
            Path dir = outDir != null ? outDir : report.toAbsolutePath().getParent().resolve("charts");
            Files.createDirectories(dir);
            List<Path> written = SchedulingReport.isSchedulingReport(report)
                    ? scheduling(SchedulingReport.read(report), dir)
                    : comparison(ComparisonReport.read(report), dir, out);
            written.forEach(p -> out.println("[chart] " + p));
            return 0;
        } catch (IOException e) {
            err.println("chart: " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException e) {
            err.println("chart: " + e.getMessage());
            return 2;
        }
    }

    // ------------------------------------------------------------------ strategy comparisons

    static List<Path> comparison(ComparisonReport r, Path dir, PrintStream out) throws IOException {
        List<Path> files = new ArrayList<>();
        String note = r.seeds().size() == 1
                ? "Simulated (" + r.kind() + "). One run per strategy" + (r.kind().equals("incident") ? " (deterministic replay)." : ".")
                : "Simulated. Mean of " + r.seeds().size() + " runs (seeds " + r.seeds().get(0) + "-"
                + r.seeds().get(r.seeds().size() - 1) + "); whisker = min-max over the runs.";

        // downtime, in seconds or minutes depending on size
        double maxMs = r.results().stream().mapToDouble(x -> x.maxDowntime().toMillis()).max().orElse(0);
        boolean minutes = maxMs >= 180_000;
        double unit = minutes ? 60_000 : 1_000;
        List<SvgChart.Bar> downtime = new ArrayList<>();
        for (StrategyResult s : r.results()) {
            downtime.add(new SvgChart.Bar(s.strategy(), s.meanDowntime().toMillis() / unit,
                    s.minDowntime().toMillis() / unit, s.maxDowntime().toMillis() / unit,
                    s.strategy() + ": mean " + Durations.format(s.meanDowntime()) + " (min "
                            + Durations.format(s.minDowntime()) + ", max " + Durations.format(s.maxDowntime()) + ")"));
        }
        files.add(write(dir, r.id() + "-downtime.svg", SvgChart.horizontalBars("Mean downtime - " + r.id(),
                "downtime (" + (minutes ? "minutes" : "seconds") + "; fewer ready instances than desired)", downtime,
                v -> Durations.format(Duration.ofMillis(Math.round(v * unit))), ChartCli::number, note)));

        files.add(write(dir, r.id() + "-wasted-restarts.svg", SvgChart.horizontalBars("Mean wasted restarts - " + r.id(),
                "restarts that failed again within the 30 s stability window, per run",
                perRun(r, RunMetrics::wastedRestarts, "wasted restarts"), ChartCli::oneDecimal, ChartCli::number, note)));

        files.add(write(dir, r.id() + "-crash-loops.svg", SvgChart.horizontalBars("Mean crash-loop entries - " + r.id(),
                "entries into CRASH_LOOP per run (gave up, or circuit open)",
                perRun(r, RunMetrics::crashLoopEntries, "crash-loop entries"), ChartCli::oneDecimal, ChartCli::number, note)));

        if (r.results().stream().allMatch(s -> s.recoverySuccessRate().isPresent())) {
            List<SvgChart.Bar> success = new ArrayList<>();
            for (StrategyResult s : r.results()) {
                double[] mm = range(s.runs().stream().filter(m -> m.successRate().isPresent())
                        .mapToDouble(m -> m.successRate().get() * 100).toArray());
                double v = s.recoverySuccessRate().get() * 100;
                success.add(new SvgChart.Bar(s.strategy(), v, mm[0], mm[1], s.strategy() + ": "
                        + String.format(Locale.ROOT, "%.1f%%", v) + " of decided episodes recovered within 5 min"
                        + (Double.isNaN(mm[0]) ? "" : String.format(Locale.ROOT, " (runs %.0f%%-%.0f%%)", mm[0], mm[1]))));
            }
            files.add(write(dir, r.id() + "-recovery-success.svg", SvgChart.horizontalBars("Recovery success rate - " + r.id(),
                    "% of failure episodes recovered within 5 min (all runs pooled)", success,
                    v -> String.format(Locale.ROOT, "%.0f%%", v), v -> String.format(Locale.ROOT, "%.0f%%", v), note)));
        } else {
            out.println("[chart] no recovery-success chart: not applicable for some strategy (nothing decided)");
        }

        if (r.results().stream().allMatch(s -> s.mttr().isPresent())) {
            List<SvgChart.Bar> mttr = new ArrayList<>();
            for (StrategyResult s : r.results()) {
                mttr.add(new SvgChart.Bar(s.strategy(), s.mttr().get().toMillis() / 1000.0, Double.NaN, Double.NaN,
                        s.strategy() + ": MTTR " + Durations.format(s.mttr().get()) + ", median "
                                + Durations.format(s.medianRecovery().orElseThrow()) + " (" + s.recoveries().size() + " recoveries)"));
            }
            files.add(write(dir, r.id() + "-mttr.svg", SvgChart.horizontalBars("Mean time to recovery - " + r.id(),
                    "seconds from the first failure of an episode until stably up again (all recoveries pooled)", mttr,
                    v -> Durations.format(Duration.ofMillis(Math.round(v * 1000))), ChartCli::number, note)));
        } else {
            out.println("[chart] no MTTR chart: some strategy never recovered");
        }
        return files;
    }

    private static List<SvgChart.Bar> perRun(ComparisonReport r, ToDoubleFunction<RunMetrics> metric, String what) {
        List<SvgChart.Bar> bars = new ArrayList<>();
        for (StrategyResult s : r.results()) {
            double[] v = s.runs().stream().mapToDouble(metric).toArray();
            double mean = java.util.Arrays.stream(v).average().orElse(0);
            double[] mm = range(v);
            bars.add(new SvgChart.Bar(s.strategy(), mean, mm[0], mm[1], s.strategy() + ": mean "
                    + oneDecimal(mean) + " " + what + " per run (min " + number(mm[0]) + ", max " + number(mm[1]) + ")"));
        }
        return bars;
    }

    // ------------------------------------------------------------------ scheduling

    static List<Path> scheduling(SchedulingReport r, Path dir) throws IOException {
        long seeds = r.rows().stream().map(SchedulingReport.Row::seed).distinct().count();
        String note = "Simulated estimates from resource requests (latency: measured). "
                + (seeds > 1 ? "Mean of " + seeds + " seeds; whisker = min-max." : "One seed.");
        List<Path> files = new ArrayList<>();
        files.add(write(dir, r.id() + "-load-imbalance.svg", SvgChart.horizontalBars("Load imbalance - " + r.id(),
                "standard deviation of node load (lower = more even)", schedBars(r, SchedulingReport.Row::loadImbalance, 1),
                v -> String.format(Locale.ROOT, "%.3f", v), v -> String.format(Locale.ROOT, "%.2f", v), note)));
        files.add(write(dir, r.id() + "-cpu-utilization.svg", SvgChart.horizontalBars("Mean CPU utilization - " + r.id(),
                "average over nodes of each node's requested CPU / its capacity, % (estimate; nodes differ in size)",
                schedBars(r, SchedulingReport.Row::meanCpuUtilization, 100),
                v -> String.format(Locale.ROOT, "%.1f%%", v), v -> String.format(Locale.ROOT, "%.0f%%", v), note)));
        files.add(write(dir, r.id() + "-placement-success.svg", SvgChart.horizontalBars("Placement success rate - " + r.id(),
                "% of requests placed", schedBars(r, SchedulingReport.Row::placementSuccessRate, 100),
                v -> String.format(Locale.ROOT, "%.1f%%", v), v -> String.format(Locale.ROOT, "%.0f%%", v), note)));
        files.add(write(dir, r.id() + "-scheduling-latency.svg", SvgChart.horizontalBars("Scheduling latency - " + r.id(),
                "microseconds per placement decision (measured on this machine)",
                schedBars(r, SchedulingReport.Row::avgSchedulingMicros, 1),
                v -> String.format(Locale.ROOT, "%.1f us", v), ChartCli::number, note)));
        return files;
    }

    private static List<SvgChart.Bar> schedBars(SchedulingReport r, ToDoubleFunction<SchedulingReport.Row> metric, double scale) {
        List<SvgChart.Bar> bars = new ArrayList<>();
        for (String s : r.schedulers()) {
            double[] st = r.stats(s, metric);
            bars.add(new SvgChart.Bar(s, st[0] * scale, st[1] * scale, st[2] * scale,
                    String.format(Locale.ROOT, "%s: mean %.3f (min %.3f, max %.3f)", s, st[0] * scale, st[1] * scale, st[2] * scale)));
        }
        return bars;
    }

    // ------------------------------------------------------------------ helpers

    private static double[] range(double[] v) {
        if (v.length == 0) {
            return new double[]{Double.NaN, Double.NaN};
        }
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (double x : v) {
            min = Math.min(min, x);
            max = Math.max(max, x);
        }
        return new double[]{min, max};
    }

    private static String number(double v) {
        return v == Math.rint(v) ? String.format(Locale.ROOT, "%.0f", v) : String.format(Locale.ROOT, "%.1f", v);
    }

    private static String oneDecimal(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static Path write(Path dir, String name, String svg) throws IOException {
        Path f = dir.resolve(name);
        Files.writeString(f, svg, StandardCharsets.UTF_8);    // regenerated from the report: overwriting is safe
        return f;
    }
}
