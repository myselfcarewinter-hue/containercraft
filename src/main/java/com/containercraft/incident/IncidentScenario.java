package com.containercraft.incident;

import com.containercraft.evaluation.EvaluationScenario;
import com.containercraft.evaluation.MetricsCollector;
import com.containercraft.evaluation.RunMetrics;
import com.containercraft.model.Incident;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The replay of a recorded incident as an evaluation scenario (Phase 7). The failure model is
 * extracted once ({@link IncidentReplayEngine#model}); every strategy is replayed against it.
 *
 * <p>The numbers of a run are those of the replayed incident(s), the same as in the replay table:
 * downtime and recovery from the first failure on (the lead-in before it is not counted); a replayed
 * incident that RESOLVED within the recovery window (5 min) is a success, one that did not resolve
 * is unrecovered. Wasted restarts come from the replay's metrics. The replay has no random parts, so
 * the seed does not matter ({@link #deterministic()} is true).
 */
public final class IncidentScenario implements EvaluationScenario {

    private final IncidentReplayEngine engine;
    private final Incident incident;
    private final int[] resources;
    private final IncidentReplayEngine.ReplayModel model;

    /**
     * @param resources {cpu millicores, memory MB} of the workload, from its events
     * @param duration  replay length, or null for the engine's default
     */
    public IncidentScenario(IncidentReplayEngine engine, Incident incident, int[] resources, Duration duration) {
        this.engine = engine;
        this.incident = incident;
        this.resources = resources.clone();
        this.model = engine.model(incident, duration);
    }

    public Incident incident() {
        return incident;
    }

    public IncidentReplayEngine.ReplayModel model() {
        return model;
    }

    @Override
    public String kind() {
        return "incident";
    }

    @Override
    public String describe() {
        return "replay of " + incident.id() + " (" + incident.workload() + ", " + incident.kind() + ", "
                + incident.cause() + ")";
    }

    @Override
    public Map<String, String> configuration() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("incident", incident.id() + " started " + incident.start() + ", status " + incident.status());
        m.put("workload", incident.workload() + " (desired " + incident.desired() + ", cpu " + resources[0]
                + "m, mem " + resources[1] + "MB)");
        m.put("recorded strategy", incident.strategy());
        m.put("recorded", "failures " + incident.failures() + ", restarts " + incident.restartAttempts()
                + ", crash-loop entries " + incident.crashLoopEntries() + ", downtime "
                + Durations.format(incident.downtime()) + ", recovery "
                + incident.recoveryDuration().map(Durations::format).orElse("-"));
        m.put("failure model", model.describe());
        return m;
    }

    @Override
    public boolean deterministic() {
        return true;
    }

    @Override
    public RunMetrics run(String strategy, long seed) {
        IncidentReplayEngine.Result r = engine.replay(incident, model, strategy, resources,
                strategy.equals(incident.strategy()));
        Duration window = MetricsCollector.Settings.DEFAULT.recoveryWindow();
        Duration observed = Duration.ZERO;
        List<Duration> recoveries = new ArrayList<>();
        int inWindow = 0;
        int unrecovered = 0;
        for (Incident i : r.incidents()) {
            observed = observed.plus(Duration.between(i.start(), i.end().orElse(i.observedUntil())));
            if (i.recoveryDuration().isPresent()) {
                Duration d = i.recoveryDuration().get();
                recoveries.add(d);
                if (d.compareTo(window) <= 0) {
                    inWindow++;
                }
            } else {
                unrecovered++;
            }
        }
        return new RunMetrics(seed, observed, r.downtime(), r.failures(), r.restarts(), r.metrics().wastedRestarts(),
                r.crashLoops(), recoveries, inWindow, unrecovered, 0);
    }
}
