package com.containercraft.chaos;

import com.containercraft.evaluation.EvaluationScenario;
import com.containercraft.evaluation.RunMetrics;
import com.containercraft.simulation.Simulation;
import com.containercraft.simulation.SimulationSetup;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A chaos experiment on the simulated test bed as an evaluation scenario (Phase 7).
 *
 * <p>Run with seed {@code s}: the simulation (workload sizes, background failures) uses {@code s},
 * and the chaos injector uses {@code chaosSeed + (s - setup.seed())}, so run 1 of the evaluation is
 * exactly the {@code chaos} command with the same options, and every further run shifts both seeds
 * by one. Every strategy gets the same seeds, so the same conditions.
 */
public final class ChaosScenario implements EvaluationScenario {

    private final SimulationSetup setup;
    private final Duration duration;
    private final List<String> scenarios;
    private final long chaosSeed;

    /**
     * @param scenarios the chaos scenarios in text form ({@link FailureScenario#parse}); validated here
     * @param chaosSeed seed of the chaos injector for the first run (normally the simulation seed)
     */
    public ChaosScenario(SimulationSetup setup, Duration duration, List<String> scenarios, long chaosSeed) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("duration must be > 0");
        }
        scenarios.forEach(FailureScenario::parse);
        this.setup = setup;
        this.duration = duration;
        this.scenarios = List.copyOf(scenarios);
        this.chaosSeed = chaosSeed;
    }

    @Override
    public String kind() {
        return "chaos";
    }

    @Override
    public String describe() {
        return scenarios.isEmpty() ? "baseline (no chaos)" : String.join(" + ", scenarios);
    }

    @Override
    public Map<String, String> configuration() {
        Map<String, String> m = new LinkedHashMap<>(setup.describe());
        m.put("duration", Durations.format(duration) + " (virtual)");
        m.put("first seed (simulation)", Long.toString(setup.seed()));
        m.put("first chaos seed", Long.toString(chaosSeed));
        return m;
    }

    @Override
    public boolean deterministic() {
        return false;
    }

    @Override
    public RunMetrics run(String strategy, long seed) {
        long chaos = chaosSeed + (seed - setup.seed());
        try (Simulation sim = setup.withSeed(seed).build(strategy, 0)) {
            sim.events().setEnabled(false);                    // not needed here; saves memory
            sim.setExperiment("eval-" + seed);
            ChaosInjector injector = new ChaosInjector(sim, chaos);
            injector.scheduleAll(new ChaosExperiment("eval-" + seed, chaos, duration,
                    scenarios.stream().map(FailureScenario::parse).toList()));
            sim.runFor(duration);
            int injected = (int) injector.injections().stream()
                    .filter(i -> i.detail().startsWith("killed") || i.detail().startsWith("oom")).count();
            return RunMetrics.of(seed, sim.workloadMetrics(), injected);
        }
    }
}
