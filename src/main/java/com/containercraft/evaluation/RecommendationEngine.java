package com.containercraft.evaluation;

import com.containercraft.util.Durations;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Recommends a restart strategy from a {@link ComparisonReport} (spec Module L). Metrics-driven: a
 * weighted score of normalized metrics. It is <b>not</b> machine learning, and it never changes
 * anything; applying a recommendation needs the user's approval (shell {@code approve}).
 *
 * <h2>Score</h2>
 * <pre>
 *   score = ( w_recovery   * N(mean downtime,        lower is better)
 *           + w_efficiency * N(mean wasted restarts, lower is better)
 *           + w_success    * N(recovery success rate, higher is better) ) / (sum of the weights used)
 * </pre>
 * <b>Normalization N</b> is min-max over the compared strategies: the best value gets 1, the worst 0,
 * the others in between in proportion. If every strategy has the same value, that metric cannot tell
 * them apart and all get 1. The score is therefore from 0 to 1 and only compares the strategies in
 * this report.
 *
 * <p><b>Missing or incomparable metrics:</b> a metric is used only if every strategy has a value
 * (success rate is empty when no failure episode was decided). Otherwise it is left out for all
 * strategies, the remaining weights are rescaled, and the explanation says so. A metric with weight 0
 * is left out too. If nothing is left, there is no recommendation.
 *
 * <p><b>Ties</b> (scores equal to 9 decimals) go to the current strategy (no needless change), then
 * to fewer mean restarts, then to the order in the report.
 */
public final class RecommendationEngine {

    /** Below this score gap the top two are reported as practically tied. */
    public static final double SMALL_GAP = 0.05;

    /** The three scored metrics. */
    public enum Component {
        RECOVERY("recovery performance", "mean downtime", false, r -> Optional.of((double) r.meanDowntime().toMillis())),
        EFFICIENCY("restart efficiency", "mean wasted restarts", false, r -> Optional.of(r.meanWastedRestarts())),
        SUCCESS("recovery success", "recovery success rate", true, StrategyResult::recoverySuccessRate);

        final String title;
        final String metric;
        final boolean higherIsBetter;
        final Function<StrategyResult, Optional<Double>> value;

        Component(String title, String metric, boolean higherIsBetter, Function<StrategyResult, Optional<Double>> value) {
            this.title = title;
            this.metric = metric;
            this.higherIsBetter = higherIsBetter;
            this.value = value;
        }

        double weight(Weights w) {
            return switch (this) {
                case RECOVERY -> w.recovery();
                case EFFICIENCY -> w.efficiency();
                case SUCCESS -> w.success();
            };
        }

        String format(double v) {
            return switch (this) {
                case RECOVERY -> Durations.format(java.time.Duration.ofMillis(Math.round(v)));
                case EFFICIENCY -> String.format(Locale.ROOT, "%.1f", v);
                case SUCCESS -> String.format(Locale.ROOT, "%.0f%%", v * 100);
            };
        }
    }

    /** One strategy's score; {@code normalized} holds the used components only. */
    public record Score(String strategy, double total, Map<Component, Double> normalized, Map<Component, Double> raw) {
    }

    /**
     * The recommendation.
     *
     * @param recommended the best-scoring strategy
     * @param current     the strategy in force, if known and evaluated
     * @param scores      every strategy, best first
     * @param used        the components that were scored
     * @param explanation the reasons, as sentences
     * @param change      true if {@code recommended} differs from {@code current}
     */
    public record Recommendation(String reportId, String recommended, Optional<String> current, Weights weights,
                                 List<Score> scores, List<Component> used, List<String> explanation, boolean change) {

        public String format() {
            StringBuilder sb = new StringBuilder();
            sb.append("recommendation from report ").append(reportId).append(" (weights: ").append(weights.describe())
                    .append(")\n");
            int w = Math.max("STRATEGY".length(), scores.stream().mapToInt(s -> label(s).length()).max().orElse(8));
            String fmt = "%-" + w + "s %9s %7s %8s   %6s %6s %6s   %5s  %s%n";
            sb.append(String.format(Locale.ROOT, fmt, "STRATEGY", "DOWNTIME", "WASTED", "SUCCESS", "N.REC", "N.EFF",
                    "N.SUC", "SCORE", ""));
            for (Score s : scores) {
                String bar = "#".repeat((int) Math.round(s.total() * 20));
                sb.append(String.format(Locale.ROOT, fmt, label(s),
                        raw(s, Component.RECOVERY), raw(s, Component.EFFICIENCY), raw(s, Component.SUCCESS),
                        norm(s, Component.RECOVERY), norm(s, Component.EFFICIENCY), norm(s, Component.SUCCESS),
                        String.format(Locale.ROOT, "%.3f", s.total()), bar));
            }
            sb.append("N.* = normalized 0..1 (1 = best of these strategies); '-' = not used in the score");
            sb.append(current.isPresent() ? "; * = current strategy.\n\n" : ".\n\n");
            explanation.forEach(line -> sb.append(line).append('\n'));
            return sb.toString();
        }

        private String label(Score s) {
            return current.filter(s.strategy()::equals).isPresent() ? s.strategy() + " *" : s.strategy();
        }

        private static String raw(Score s, Component c) {
            Double v = s.raw().get(c);
            return v == null ? "-" : c.format(v);
        }

        private static String norm(Score s, Component c) {
            Double v = s.normalized().get(c);
            return v == null ? "-" : String.format(Locale.ROOT, "%.2f", v);
        }
    }

    /**
     * @param current the strategy currently in force (null if unknown); it gets the tie-break and the
     *                explanation compares against it
     * @throws IllegalArgumentException if no metric can be compared with these weights
     */
    public Recommendation recommend(ComparisonReport report, Weights weights, String current) {
        List<StrategyResult> results = report.results();
        List<String> explanation = new ArrayList<>();
        List<Component> used = new ArrayList<>();
        Map<Component, double[]> minMax = new EnumMap<>(Component.class);
        for (Component c : Component.values()) {
            List<String> missing = results.stream().filter(r -> c.value.apply(r).isEmpty()).map(StrategyResult::strategy).toList();
            if (c.weight(weights) == 0) {
                continue;
            }
            if (!missing.isEmpty()) {
                explanation.add("Not scored: " + c.title + " (" + c.metric + ") is not applicable for "
                        + String.join(", ", missing) + " (no failure episode was decided), so it cannot be compared;"
                        + " the other weights were rescaled.");
                continue;
            }
            used.add(c);
            double min = results.stream().mapToDouble(r -> c.value.apply(r).orElseThrow()).min().orElseThrow();
            double max = results.stream().mapToDouble(r -> c.value.apply(r).orElseThrow()).max().orElseThrow();
            minMax.put(c, new double[]{min, max});
        }
        if (used.isEmpty()) {
            throw new IllegalArgumentException("no metric can be compared with weights " + weights.describe()
                    + "; choose other weights");
        }
        double weightSum = used.stream().mapToDouble(c -> c.weight(weights)).sum();

        List<Score> scores = new ArrayList<>();
        for (StrategyResult r : results) {
            Map<Component, Double> norm = new EnumMap<>(Component.class);
            Map<Component, Double> raw = new EnumMap<>(Component.class);
            double total = 0;
            for (Component c : Component.values()) {
                c.value.apply(r).ifPresent(v -> raw.put(c, v));
            }
            for (Component c : used) {
                double v = raw.get(c);
                double[] mm = minMax.get(c);
                double n = mm[1] == mm[0] ? 1.0
                        : c.higherIsBetter ? (v - mm[0]) / (mm[1] - mm[0]) : (mm[1] - v) / (mm[1] - mm[0]);
                norm.put(c, n);
                total += c.weight(weights) * n;
            }
            scores.add(new Score(r.strategy(), total / weightSum, norm, raw));
        }
        Optional<String> cur = Optional.ofNullable(current).filter(c -> report.result(c).isPresent());
        Comparator<Score> order = Comparator.comparingDouble((Score s) -> -round(s.total()))
                .thenComparing(s -> cur.map(c -> c.equals(s.strategy()) ? 0 : 1).orElse(0))
                .thenComparingDouble(s -> report.result(s.strategy()).orElseThrow().meanRestarts())
                .thenComparingInt(s -> results.indexOf(report.result(s.strategy()).orElseThrow()));
        scores.sort(order);
        Score best = scores.get(0);

        List<String> reasons = new ArrayList<>();
        reasons.add(String.format(Locale.ROOT, "Recommended: %s (score %.3f of 1).", best.strategy(), best.total()));
        for (Component c : used) {
            double[] mm = minMax.get(c);
            double v = best.raw().get(c);
            if (mm[0] == mm[1]) {
                reasons.add("- All strategies have the same " + c.metric + " (" + c.format(v) + "), so it does not decide.");
                continue;
            }
            Score other = scores.stream().filter(s -> s != best)
                    .max(Comparator.comparingDouble(s -> s.normalized().get(c))).orElseThrow();
            double bestValue = c.higherIsBetter ? mm[1] : mm[0];
            if (v == bestValue) {
                double otherValue = other.raw().get(c);
                reasons.add("- " + (c.higherIsBetter ? "Highest " : "Lowest ") + c.metric + ": " + c.format(v)
                        + (otherValue == v ? " (tied with " + other.strategy() + ")."
                        : " (next best: " + other.strategy() + " with " + c.format(otherValue) + ")."));
            } else {
                Score top = scores.stream().filter(s -> s.raw().get(c) == bestValue).findFirst().orElseThrow();
                reasons.add("- Trade-off: its " + c.metric + " is " + c.format(v) + "; best is " + top.strategy()
                        + " with " + c.format(bestValue) + ".");
            }
        }
        if (cur.isPresent()) {
            if (cur.get().equals(best.strategy())) {
                reasons.add("The current strategy is already the best for these weights: keep it.");
            } else {
                Score c = scores.stream().filter(s -> s.strategy().equals(cur.get())).findFirst().orElseThrow();
                List<String> diffs = new ArrayList<>();
                for (Component comp : Component.values()) {
                    if (c.raw().containsKey(comp) && best.raw().containsKey(comp)) {
                        diffs.add(comp.metric + " " + comp.format(c.raw().get(comp)) + " -> "
                                + comp.format(best.raw().get(comp)));
                    }
                }
                reasons.add(String.format(Locale.ROOT, "Compared with the current strategy %s (score %.3f): %s.",
                        cur.get(), c.total(), String.join(", ", diffs)));
            }
        } else if (current != null) {
            reasons.add("The current strategy " + current + " was not part of this evaluation, so it cannot be compared.");
        }
        if (results.stream().allMatch(r -> r.recoveries().isEmpty())
                && results.stream().anyMatch(r -> r.recoverySuccessRate().isPresent())) {
            reasons.add("Warning: no strategy recovered in this evaluation (the fault did not end). A restart strategy"
                    + " cannot fix such a fault; the score only compares how much service each keeps meanwhile and at"
                    + " what restart cost. Fix the cause of the failures.");
        }
        if (scores.size() > 1 && best.total() - scores.get(1).total() < SMALL_GAP) {
            reasons.add(String.format(Locale.ROOT, "Weak evidence: the top two scores differ by only %.3f; treat them as "
                    + "practically tied (more runs or other weights may change the order).", best.total() - scores.get(1).total()));
        }
        reasons.add("Based on " + report.seeds().size() + " run(s) per strategy of report " + report.id()
                + " (simulated). This is a weighted score of measured metrics, not machine learning.");
        reasons.addAll(explanation);
        boolean change = cur.map(c -> !c.equals(best.strategy())).orElse(false);
        return new Recommendation(report.id(), best.strategy(), cur, weights, scores, used, reasons, change);
    }

    private static double round(double v) {
        return Math.round(v * 1e9) / 1e9;
    }
}
