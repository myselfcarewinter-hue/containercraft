package com.containercraft.evaluation;

import java.util.Map;

/**
 * The conditions a strategy is tested under (Strategy pattern for the {@link PolicyEvaluator}). Every
 * call to {@link #run} builds a fresh simulation, so runs never influence each other, and the same
 * strategy and seed always give the same result.
 *
 * <p>Implementations: {@code chaos.ChaosScenario} (a chaos experiment on the simulated test bed) and
 * {@code incident.IncidentScenario} (the replay of a recorded incident).
 */
public interface EvaluationScenario {

    /** {@code chaos} or {@code incident}. */
    String kind();

    /** One line for people, e.g. the scenarios or the incident id. */
    String describe();

    /** Every setting that determines the result, recorded in the report (spec section 25). */
    Map<String, String> configuration();

    /**
     * True if the seed does not change the result (a replay has no random parts), so one run per
     * strategy is enough.
     */
    boolean deterministic();

    /**
     * Runs the scenario once under {@code strategy}.
     *
     * @param seed the run's seed; the evaluator gives every strategy the same seeds
     */
    RunMetrics run(String strategy, long seed);
}
