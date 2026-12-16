package com.containercraft.ui.model;

import com.containercraft.events.DomainEvent;
import com.containercraft.incident.IncidentManager;
import com.containercraft.model.Incident;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What the Incidents page shows about incidents, without JavaFX (so it is unit-tested): plain-word
 * labels, how serious each one is, the list filter, the timeline and the markers of the time strip.
 * Incidents themselves are never stored; they are recomputed from the event log (Phase 6 decision).
 */
public final class IncidentView {

    private IncidentView() {
    }

    public static String kind(Incident.Kind k) {
        return switch (k) {
            case SINGLE_FAILURE -> "Single failure";
            case REPEATED_FAILURE -> "Repeated failures";
            case CRASH_LOOP -> "Crash loop";
        };
    }

    public static String status(Incident.Status s) {
        return switch (s) {
            case OPEN -> "Open";
            case RESOLVED -> "Resolved";
            case ABANDONED -> "Abandoned";
        };
    }

    /** Open crash loops are bad, other open incidents warn, resolved is good, abandoned is idle. */
    public static WorkloadStatus.Level level(Incident i) {
        return switch (i.status()) {
            case OPEN -> i.kind() == Incident.Kind.CRASH_LOOP ? WorkloadStatus.Level.BAD : WorkloadStatus.Level.WARN;
            case RESOLVED -> WorkloadStatus.Level.GOOD;
            case ABANDONED -> WorkloadStatus.Level.IDLE;
        };
    }

    /** "1m 12s", "ongoing" while open, "-" when it was abandoned. */
    public static String recovery(Incident i) {
        return i.recoveryDuration().map(Durations::format)
                .orElse(i.status() == Incident.Status.OPEN ? "ongoing" : "-");
    }

    /**
     * Newest first, optionally only one workload and/or one status.
     *
     * @param workload null for every workload
     * @param status   null for every status
     */
    public static List<Incident> filter(List<Incident> all, String workload, Incident.Status status) {
        return all.stream()
                .filter(i -> workload == null || i.workload().equals(workload))
                .filter(i -> status == null || i.status() == status)
                .sorted(Comparator.comparing(Incident::start).reversed().thenComparing(Incident::id, Comparator.reverseOrder()))
                .toList();
    }

    /** The incident's events in time order (its workload, from its start to its end or "now"). */
    public static List<DomainEvent> timeline(Incident i, List<DomainEvent> events) {
        return IncidentManager.timeline(events, i);
    }

    /** What a time-strip marker stands for. */
    public enum MarkerType { FAILURE, GAVE_UP, RESTART, RECOVERED }

    /**
     * One marker on the time strip.
     *
     * @param position 0 (incident start) .. 1 (its end, or "now" while open)
     */
    public record Marker(double position, MarkerType type, DomainEvent event) {
    }

    /** Failures, give-ups, restart starts and recoveries, placed along the incident's time span. */
    public static List<Marker> markers(Incident i, List<DomainEvent> timeline) {
        Instant from = i.start();
        Instant to = i.end().orElse(i.observedUntil());
        long span = Math.max(1, Duration.between(from, to).toMillis());
        List<Marker> out = new ArrayList<>();
        for (DomainEvent e : timeline) {
            MarkerType t = switch (e.type()) {
                case PROCESS_CRASHED, HEALTH_CHECK_FAILED -> MarkerType.FAILURE;
                case CRASH_LOOP_ENTERED -> MarkerType.GAVE_UP;
                case RESTART_STARTED -> MarkerType.RESTART;
                case RESTART_COMPLETED, HEALTH_RECOVERED -> MarkerType.RECOVERED;
                default -> null;
            };
            if (t != null) {
                double p = Duration.between(from, e.at()).toMillis() / (double) span;
                out.add(new Marker(Math.max(0, Math.min(1, p)), t, e));
            }
        }
        return out;
    }
}
