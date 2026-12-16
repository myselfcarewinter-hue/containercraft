package com.containercraft.model;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * A failure, or a sequence of related failures, of one workload (spec Module I).
 *
 * <p>Incidents are not stored: the {@code IncidentManager} computes them from the event log every
 * time (decision 2: the log is the source of truth, incidents are a projection). Ids are numbered in
 * log order ({@code INC-001}, ...), so they stay the same as the log grows.
 *
 * @param id                 {@code INC-001}, ... in order of start
 * @param workload           the affected workload
 * @param start              time of the first failure
 * @param end                RESOLVED: when every failed instance was up again; ABANDONED: when it
 *                           was stopped; OPEN: empty
 * @param status             see {@link Status}
 * @param kind               see {@link Kind}
 * @param cause              short cause category, e.g. {@code crash (exit code 3)}, {@code chaos},
 *                           {@code oom (simulated)}, {@code health check}, {@code launch failure}
 * @param causeDetail        the recorded reason of the first failure
 * @param strategy           the restart strategy in force when the incident started
 * @param experiment         chaos experiment id, if the failures came from an experiment
 * @param instances          ids of the instances that failed in it
 * @param desired            desired instance count when it started
 * @param failures           number of failures (crashes, kills, failed launches, failed health checks)
 * @param restartAttempts    number of automatic restarts started
 * @param crashLoopEntries   number of times an instance entered CRASH_LOOP
 * @param downtime           time with fewer up instances than desired, from start to end (or to the
 *                           observation end while OPEN)
 * @param observedUntil      end of what is known: the end, or the time the incidents were computed
 * @param failureEventIds    ids of the failure events (crash, health check failed, crash loop entered)
 * @param recoveryEventIds   ids of the recovery events (restart requested/started/completed,
 *                           health recovered, started again)
 * @param failurePoints      every failure with its time and how long the failed run had been up
 *                           (input of the replay failure model)
 * @param startupEstimate    median time from launch to ready for this workload, from the log
 * @param endReason          why it ended ({@code recovered}, {@code manual stop}, ...), empty while OPEN
 * @param manualStarts       times a person started a failed instance of it again (for example after a
 *                           crash loop) while it was open; the replay repeats them (an outside action,
 *                           like a failure), never the strategy's own restarts
 */
public record Incident(String id, String workload, Instant start, Optional<Instant> end, Status status, Kind kind,
                       String cause, String causeDetail, String strategy, Optional<String> experiment,
                       Set<String> instances, int desired, int failures, int restartAttempts,
                       int crashLoopEntries, Duration downtime, Instant observedUntil,
                       List<String> failureEventIds, List<String> recoveryEventIds,
                       List<FailurePoint> failurePoints, Duration startupEstimate, String endReason,
                       List<Instant> manualStarts) {

    /** Lifecycle of an incident. */
    public enum Status {
        /** Still failing, or recovered but not yet stable for the stability window. */
        OPEN,
        /** Every failed instance came back up and stayed up for the stability window. */
        RESOLVED,
        /** Stopped (by the user or at shutdown) before it recovered. */
        ABANDONED
    }

    /** What kind of failure pattern it was: a single crash and a crash loop are distinguishable. */
    public enum Kind {
        /** Exactly one failure. */
        SINGLE_FAILURE,
        /** Several failures, but the strategy never gave up or paused. */
        REPEATED_FAILURE,
        /** At least one instance entered CRASH_LOOP. */
        CRASH_LOOP
    }

    /**
     * One failure inside an incident.
     *
     * @param instanceId the instance that failed
     * @param at         when it failed
     * @param upFor      how long that run had been up (ready) when it failed; empty if it failed
     *                   before becoming ready (during startup, or the launch itself failed)
     */
    public record FailurePoint(String instanceId, Instant at, Optional<Duration> upFor) {
        public FailurePoint {
            Objects.requireNonNull(instanceId);
            Objects.requireNonNull(at);
            Objects.requireNonNull(upFor);
        }
    }

    public Incident {
        Objects.requireNonNull(id);
        Objects.requireNonNull(workload);
        Objects.requireNonNull(start);
        Objects.requireNonNull(end);
        Objects.requireNonNull(status);
        Objects.requireNonNull(kind);
        instances = Set.copyOf(instances);
        failureEventIds = List.copyOf(failureEventIds);
        recoveryEventIds = List.copyOf(recoveryEventIds);
        failurePoints = List.copyOf(failurePoints);
        manualStarts = List.copyOf(manualStarts);
    }

    /** An incident without manual starts. */
    public Incident(String id, String workload, Instant start, Optional<Instant> end, Status status, Kind kind,
                    String cause, String causeDetail, String strategy, Optional<String> experiment,
                    Set<String> instances, int desired, int failures, int restartAttempts,
                    int crashLoopEntries, Duration downtime, Instant observedUntil,
                    List<String> failureEventIds, List<String> recoveryEventIds,
                    List<FailurePoint> failurePoints, Duration startupEstimate, String endReason) {
        this(id, workload, start, end, status, kind, cause, causeDetail, strategy, experiment, instances, desired,
                failures, restartAttempts, crashLoopEntries, downtime, observedUntil, failureEventIds,
                recoveryEventIds, failurePoints, startupEstimate, endReason, List.of());
    }

    /** Start to end; empty while OPEN. */
    public Optional<Duration> recoveryDuration() {
        return status == Status.RESOLVED ? end.map(e -> Duration.between(start, e)) : Optional.empty();
    }

    /** Time from the first to the last failure. */
    public Duration failureSpan() {
        Instant last = failurePoints.isEmpty() ? start : failurePoints.get(failurePoints.size() - 1).at();
        return Duration.between(start, last);
    }
}
