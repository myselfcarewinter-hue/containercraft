package com.containercraft.ui.model;

import com.containercraft.evaluation.Weights;
import com.containercraft.recovery.StrategyFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Policy comparison form without JavaFX: the goals in plain words, the strategies offered as
 * check boxes, and the check of what the user chose (unit-tested). The current strategy and the one
 * recorded in the incident are always compared by the service, so they are not part of the choice.
 */
public final class PolicyForm {

    private PolicyForm() {
    }

    /** Goal shown to the user -> weights of the recommendation (the spec's named objectives). */
    public static final Map<String, Weights> GOALS;

    static {
        Map<String, Weights> g = new LinkedHashMap<>();
        g.put("Balanced", Weights.OBJECTIVES.get("balanced"));
        g.put("Lowest downtime", Weights.OBJECTIVES.get("lowest-downtime"));
        g.put("Fewest restarts", Weights.OBJECTIVES.get("fewest-restarts"));
        g.put("Highest recovery success", Weights.OBJECTIVES.get("highest-success"));
        GOALS = java.util.Collections.unmodifiableMap(g);
    }

    /** The strategies offered as check boxes: one of each kind, with the documented defaults. */
    public static final List<String> OFFERED = List.of(
            "always:delay=1s",
            "on-failure",
            "backoff:initial=1s,max=30s,attempts=5",
            "circuit-breaker:threshold=3,window=60s,cooldown=30s");

    /** Either the strategies to compare, or a message saying what is wrong. */
    public record Choice(List<String> alternatives, Optional<String> error) {
    }

    /**
     * @param checked the ticked strategies
     * @param extra   one more strategy typed by the user, or blank
     */
    public static Choice choose(List<String> checked, String extra) {
        List<String> out = new ArrayList<>(checked);
        String e = extra == null ? "" : extra.trim();
        if (!e.isEmpty()) {
            try {
                StrategyFactory.validate(e);
            } catch (IllegalArgumentException ex) {
                return new Choice(List.of(), Optional.of("\"" + e + "\" is not a valid strategy: " + ex.getMessage()));
            }
            if (!out.contains(e)) {
                out.add(e);
            }
        }
        if (out.isEmpty()) {
            return new Choice(List.of(), Optional.of("Tick at least one strategy to compare with the current one."));
        }
        return new Choice(List.copyOf(out), Optional.empty());
    }
}
