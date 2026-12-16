package com.containercraft.ui.model;

import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.RecommendationEngine;
import com.containercraft.evaluation.StrategyResult;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * The bar charts of the Policy comparison page, computed from a comparison report and its
 * recommendation (no JavaFX, so it is unit-tested). Every chart lists the strategies in the same order
 * (best score first), highlights the best value of each chart (the recommended strategy in the Score
 * chart; nothing if all values are equal), tags the current one, and carries the exact value as text.
 * Earlier every chart highlighted the recommended strategy, so "Wasted restarts (lower is better)"
 * highlighted the worst value when the recommendation won on downtime (found by hand-testing).
 * A metric that is not applicable for a strategy shows "-" and an empty bar, never 0.
 */
public final class PolicyCharts {

    private PolicyCharts() {
    }

    /**
     * One bar.
     *
     * @param value       bar length in the chart's unit; 0 when not applicable
     * @param text        the value as shown next to the bar
     * @param applicable  false: the metric does not apply ("-")
     * @param best        the best value of this chart (highlighted)
     */
    public record Bar(String strategy, double value, String text, boolean applicable, boolean best,
                      boolean current) {
    }

    /** One chart: a title, which direction is better, and its bars. */
    public record Chart(String title, String hint, List<Bar> bars) {
    }

    public static List<Chart> of(ComparisonReport report, RecommendationEngine.Recommendation rec) {
        List<String> order = rec.scores().stream().map(RecommendationEngine.Score::strategy).toList();
        String best = rec.recommended();                        // the Score chart highlights it
        String current = rec.current().orElse(null);

        List<Chart> charts = new ArrayList<>();
        List<Bar> score = new ArrayList<>();
        for (RecommendationEngine.Score s : rec.scores()) {
            score.add(new Bar(s.strategy(), s.total(), String.format(Locale.ROOT, "%.2f", s.total()), true,
                    s.strategy().equals(best), s.strategy().equals(current)));
        }
        charts.add(new Chart("Score", "Weighted score of 1; higher is better", score));
        charts.add(metric(report, order, current, "Mean downtime", "Lower is better", true,
                r -> Optional.of((double) r.meanDowntime().toMillis()), v -> Durations.format(Duration.ofMillis(Math.round(v)))));
        charts.add(metric(report, order, current, "Wasted restarts", "Restarts that failed again soon; lower is better", true,
                r -> Optional.of(r.meanWastedRestarts()), v -> String.format(Locale.ROOT, "%.1f", v)));
        charts.add(metric(report, order, current, "Recovery success", "Failures recovered within 5 min; higher is better", false,
                StrategyResult::recoverySuccessRate, v -> String.format(Locale.ROOT, "%.0f%%", v * 100)));
        return charts;
    }

    private static Chart metric(ComparisonReport report, List<String> order, String current, String title,
                                String hint, boolean lowerIsBetter, Function<StrategyResult, Optional<Double>> value,
                                Function<Double, String> format) {
        List<Optional<Double>> values = order.stream().map(s -> report.result(s).flatMap(value)).toList();
        List<Double> present = values.stream().flatMap(Optional::stream).toList();
        Double top = present.isEmpty() ? null
                : lowerIsBetter ? present.stream().min(Double::compare).orElseThrow()
                : present.stream().max(Double::compare).orElseThrow();
        boolean allEqual = present.stream().distinct().count() <= 1;   // nothing stands out: no highlight
        List<Bar> bars = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            String s = order.get(i);
            Optional<Double> v = values.get(i);
            boolean isBest = !allEqual && v.isPresent() && v.get().equals(top);
            bars.add(new Bar(s, v.orElse(0.0), v.map(format).orElse("-"), v.isPresent(), isBest, s.equals(current)));
        }
        return new Chart(title, hint, bars);
    }
}
