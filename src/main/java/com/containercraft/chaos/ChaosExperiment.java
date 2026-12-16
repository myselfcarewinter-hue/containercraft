package com.containercraft.chaos;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * A complete, repeatable chaos experiment (spec Module G "chaos experiments must be configurable"):
 * the failure scenarios (each with its type, target, probability where relevant and failure time),
 * how long the experiment runs, and the random seed. Running the same experiment twice gives the
 * same result.
 *
 * @param id        name used in reports (Phase 6 attaches it to events and incidents)
 * @param seed      seed for the chaos randomness (RandomCrash draws)
 * @param duration  virtual time the experiment runs
 * @param scenarios failures to inject; may be empty (a baseline run)
 */
public record ChaosExperiment(String id, long seed, Duration duration, List<FailureScenario> scenarios) {

    public ChaosExperiment {
        Objects.requireNonNull(id, "id");
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("duration must be > 0");
        }
        scenarios = List.copyOf(scenarios);
    }
}
