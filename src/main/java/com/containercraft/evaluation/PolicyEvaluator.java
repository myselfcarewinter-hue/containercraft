package com.containercraft.evaluation;

import com.containercraft.recovery.StrategyFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * What-if evaluation (spec Module K): runs one scenario under several restart strategies, with the
 * same seeds for every strategy, and collects the results in a {@link ComparisonReport}.
 *
 * <p>Fairness: every strategy gets the same scenario object and the same list of seeds
 * ({@code baseSeed, baseSeed + 1, ...}); every run builds a fresh simulation. So any difference
 * between strategies comes from their own restart decisions, not from different conditions.
 * Deterministic scenarios (replays) are run once per strategy, since more runs would repeat it exactly.
 *
 * <p>Stateless and thread-safe; a run itself is single-threaded (the simulation enforces it).
 */
public final class PolicyEvaluator {

    /**
     * @param strategies the strategies to compare, in display order (duplicates are dropped)
     * @param runs       repetitions per strategy (at least 1)
     * @param createdAt  real time of the evaluation, recorded in the report
     * @throws IllegalArgumentException if a strategy is invalid, or runs &lt; 1
     */
    public ComparisonReport evaluate(EvaluationScenario scenario, List<String> strategies, int runs, long baseSeed,
                                     String reportId, Instant createdAt) {
        if (runs < 1) {
            throw new IllegalArgumentException("runs must be at least 1");
        }
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(strategies.stream().map(String::trim).toList()));
        if (unique.isEmpty()) {
            throw new IllegalArgumentException("give at least one strategy to evaluate");
        }
        for (String s : unique) {
            try {
                StrategyFactory.validate(s);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("invalid strategy '" + s + "': " + e.getMessage(), e);
            }
        }
        List<String> notes = new ArrayList<>();
        int effectiveRuns = runs;
        if (scenario.deterministic() && runs > 1) {
            effectiveRuns = 1;
            notes.add("this scenario has no random parts, so " + runs + " runs would give identical results; ran once");
        }
        List<Long> seeds = new ArrayList<>();
        for (int k = 0; k < effectiveRuns; k++) {
            seeds.add(baseSeed + k);
        }
        List<StrategyResult> results = new ArrayList<>();
        for (String strategy : unique) {
            List<RunMetrics> list = new ArrayList<>();
            for (long seed : seeds) {
                list.add(scenario.run(strategy, seed));
            }
            results.add(new StrategyResult(strategy, list));
        }
        if (effectiveRuns == 1 && !scenario.deterministic()) {
            notes.add("one run per strategy: a single seed can be lucky or unlucky; use --runs for more evidence");
        }
        Map<String, String> config = new LinkedHashMap<>(scenario.configuration());
        return new ComparisonReport(reportId, createdAt, scenario.kind(), scenario.describe(), config, seeds,
                results, notes);
    }
}
