package com.containercraft.ui;

import com.containercraft.events.DomainEvent;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Short texts for the UI: times in local time, events in one line. */
public final class Format {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private Format() {
    }

    /** Local wall-clock time, e.g. {@code 14:03:21}. */
    public static String time(Instant at) {
        return TIME.format(at);
    }

    /** One line, e.g. {@code web-1  RUNNING -> FAILED  (exit code 3 after 2145ms)}. */
    public static String event(DomainEvent e) {
        StringBuilder sb = new StringBuilder(e.instanceId() != null ? e.instanceId() : e.workload());
        if (e.type().isLifecycle()) {
            sb.append("  ").append(e.data().getOrDefault("from", "?")).append(" → ").append(e.data().getOrDefault("to", "?"));
        } else {
            sb.append("  ").append(e.type().name().replace('_', ' ').toLowerCase());
        }
        String reason = e.data().get("reason");
        if (reason != null && !reason.isBlank()) {
            sb.append("  (").append(reason).append(')');
        }
        return sb.toString();
    }
}
