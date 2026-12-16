package com.containercraft.evaluation;

import java.util.Locale;
import java.util.Map;

/**
 * Evaluation weights of the {@link RecommendationEngine} (spec Module L: "configurable evaluation
 * weights"). Only their ratio matters; they need not add up to 1.
 *
 * @param recovery   weight of recovery performance (mean downtime, lower is better)
 * @param efficiency weight of restart efficiency (mean wasted restarts, lower is better)
 * @param success    weight of recovery success (recovery success rate, higher is better)
 */
public record Weights(double recovery, double efficiency, double success) {

    /** Default: a balance between downtime and restart overhead, with some weight on success. */
    public static final Weights BALANCED = new Weights(0.4, 0.3, 0.3);

    /** Named objectives from the spec. */
    public static final Map<String, Weights> OBJECTIVES = Map.of(
            "balanced", BALANCED,
            "lowest-downtime", new Weights(1, 0, 0),
            "fewest-restarts", new Weights(0, 1, 0),
            "highest-success", new Weights(0, 0, 1));

    public Weights {
        if (!(recovery >= 0 && efficiency >= 0 && success >= 0) || recovery + efficiency + success <= 0) {
            throw new IllegalArgumentException("weights must be zero or positive numbers, and not all zero");
        }
    }

    /**
     * Parses a named objective ({@code balanced}, {@code lowest-downtime}, {@code fewest-restarts},
     * {@code highest-success}) or three numbers {@code recovery,efficiency,success}, e.g. {@code 0.5,0.2,0.3}.
     */
    public static Weights parse(String text) {
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (OBJECTIVES.containsKey(t)) {
            return OBJECTIVES.get(t);
        }
        String[] parts = t.split(",");
        if (parts.length != 3) {
            throw new IllegalArgumentException("weights: give an objective (" + String.join(", ",
                    OBJECTIVES.keySet().stream().sorted().toList()) + ") or three numbers recovery,efficiency,success");
        }
        try {
            return new Weights(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2]));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("weights: '" + text + "' is not three numbers");
        }
    }

    public String describe() {
        return String.format(Locale.ROOT, "recovery %.2f, efficiency %.2f, success %.2f", recovery, efficiency, success);
    }
}
