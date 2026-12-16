package com.containercraft.ui.model;

import com.containercraft.events.DomainEvent;

/**
 * Plain-English wording for events in the live timeline: a short title ("web-1 crashed"), a detail line
 * (exit code, reason) and a tone that picks the icon color. Pure: unit-tested without JavaFX.
 */
public final class EventText {

    /** good = recovered/started, bad = failure, busy = restart in progress, warn = chaos/health, info = the rest. */
    public enum Tone { GOOD, BAD, BUSY, WARN, INFO }

    private EventText() {
    }

    /** Who the event is about: the instance if there is one, else the workload. */
    public static String subject(DomainEvent e) {
        if (e.instanceId() != null) {
            return e.instanceId();
        }
        return e.workload() != null ? e.workload() : "Container Craft";
    }

    public static String title(DomainEvent e) {
        String who = subject(e);
        return switch (e.type()) {
            case WORKLOAD_CREATED -> who + " deployed";
            case WORKLOAD_RESTORED -> who + " restored";
            case WORKLOAD_STOPPED -> who + " stopped by you";
            case WORKLOAD_STARTED -> who + " started by you";
            case WORKLOAD_RESTARTED -> who + " restarted by you";
            case WORKLOAD_SCALED -> who + " scaled to " + e.data().getOrDefault("instances", "?");
            case WORKLOAD_REMOVED -> who + " removed";
            case STRATEGY_CHANGED -> who + " strategy changed";
            case PROCESS_STARTING -> who + " starting";
            case PROCESS_STARTED -> who + " running";
            case PROCESS_CRASHED -> who + " crashed";
            case PROCESS_EXITED -> who + " exited";
            case HEALTH_CHECK_FAILED -> who + " health check failed";
            case HEALTH_RECOVERED -> who + " healthy again";
            case RESTART_REQUESTED -> who + " restart scheduled";
            case RESTART_STARTED -> who + " restarting";
            // Not "recovered": that word means "stayed up for the stability window" (metrics, incidents).
            case RESTART_COMPLETED -> who + " running again";
            case CRASH_LOOP_ENTERED -> who + " in crash loop";
            case PROCESS_STOPPING -> who + " stopping";
            case PROCESS_STOPPED -> who + " stopped";
            case CHAOS_INJECTED -> "Chaos on " + who;
            case RESOURCE_SPIKE -> who + " resource spike (simulated)";
            case NODE_OVERLOADED -> "Node overloaded (simulated)";
            case SIMULATION_ENDED -> "Simulation ended";
            case RECOMMENDATION_MADE -> "Recommendation for " + who;
            case RECOMMENDATION_APPROVED -> "Recommendation approved for " + who;
            case RECOMMENDATION_REJECTED -> "Recommendation rejected for " + who;
        };
    }

    /** Extra facts in one line; empty if there are none. */
    public static String detail(DomainEvent e) {
        StringBuilder b = new StringBuilder();
        String reason = e.get("reason").orElse("");
        if (!reason.contains("exit code")) {                   // the reason often says it already
            e.get("exitCode").ifPresent(c -> b.append("exit code ").append(c));
        }
        switch (e.type()) {
            case STRATEGY_CHANGED -> add(b, "now " + e.data().getOrDefault("strategy", "?"));
            case RECOMMENDATION_MADE -> add(b, e.data().getOrDefault("current", "?") + " → "
                    + e.data().getOrDefault("recommended", "?"));
            case RECOMMENDATION_APPROVED, RECOMMENDATION_REJECTED -> add(b, e.data().getOrDefault("from", "?")
                    + " → " + e.data().getOrDefault("to", "?"));
            case CHAOS_INJECTED -> e.get("detail").ifPresent(d -> add(b, d));
            default -> {
            }
        }
        if (!reason.isBlank()) {
            add(b, reason);
        }
        return b.toString();
    }

    public static Tone tone(DomainEvent e) {
        return switch (e.type()) {
            case PROCESS_STARTED, RESTART_COMPLETED, HEALTH_RECOVERED, WORKLOAD_CREATED, RECOMMENDATION_APPROVED -> Tone.GOOD;
            case PROCESS_CRASHED, CRASH_LOOP_ENTERED -> Tone.BAD;
            case PROCESS_STARTING, RESTART_REQUESTED, RESTART_STARTED, PROCESS_STOPPING -> Tone.BUSY;
            case CHAOS_INJECTED, HEALTH_CHECK_FAILED, RESOURCE_SPIKE, NODE_OVERLOADED, PROCESS_EXITED -> Tone.WARN;
            default -> Tone.INFO;
        };
    }

    private static void add(StringBuilder b, String s) {
        if (b.length() > 0) {
            b.append(" · ");
        }
        b.append(s);
    }
}
