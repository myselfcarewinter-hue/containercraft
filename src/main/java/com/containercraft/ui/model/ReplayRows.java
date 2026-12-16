package com.containercraft.ui.model;

import com.containercraft.incident.IncidentReplayEngine;
import com.containercraft.model.Incident;
import com.containercraft.util.Durations;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The rows of the Incidents page's replay table: first what was recorded, then one simulated replay
 * per strategy (the first replay uses the recorded strategy, so the reader can check how close the
 * simulation is to reality). Same numbers as the shell's {@code incident replay}.
 */
public final class ReplayRows {

    private ReplayRows() {
    }

    /**
     * One table row; text cells are already formatted ("-" when not applicable, never 0).
     *
     * @param kind "Recorded", "Replay (recorded strategy)" or "Replay"
     */
    public record Row(String strategy, String kind, boolean recorded, String status, int failures, int restarts,
                      String wasted, int crashLoops, String downtime, long downtimeMillis, String recovery) {
    }

    public static List<Row> of(IncidentReplayEngine.Report report) {
        List<Row> rows = new ArrayList<>();
        Incident i = report.incident();
        rows.add(new Row(i.strategy(), "Recorded", true, IncidentView.status(i.status()), i.failures(),
                i.restartAttempts(), "-", i.crashLoopEntries(), Durations.format(i.downtime()),
                i.downtime().toMillis(), IncidentView.recovery(i)));
        for (IncidentReplayEngine.Result r : report.results()) {
            rows.add(new Row(r.strategy(), r.original() ? "Replay (recorded strategy)" : "Replay", false,
                    replayStatus(r.status()), r.failures(), r.restarts(), Integer.toString(r.metrics().wastedRestarts()),
                    r.crashLoops(), Durations.format(r.downtime()), r.downtime().toMillis(),
                    r.recovery().map(Durations::format).orElse("-")));
        }
        return rows;
    }

    /** "RESOLVED" -> "Resolved", "NONE" -> "No failure". */
    static String replayStatus(String s) {
        if ("NONE".equals(s)) {
            return "No failure";
        }
        return Optional.ofNullable(s).map(x -> x.charAt(0) + x.substring(1).toLowerCase(java.util.Locale.ROOT)).orElse("-");
    }

    /** The replay with the least downtime, if any replay ran (ties: the first one). */
    public static Optional<Row> lowestDowntime(List<Row> rows) {
        return rows.stream().filter(r -> !r.recorded()).min(java.util.Comparator.comparingLong(Row::downtimeMillis));
    }
}
