package com.containercraft.events;

import com.containercraft.lifecycle.LifecycleState;

import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * One immutable fact that happened (spec Module H). Events are never changed or deleted; the event
 * log only appends them.
 *
 * <p>Fields required by the spec: unique id, type, workload, timestamp, data, and the experiment id
 * when applicable. The <b>incident id is not stored on events</b>: incidents are a projection
 * computed from the events later (decision 2), and each incident lists the ids of its events.
 *
 * @param id         unique id (a UUID in real mode, {@code sim-N} in a simulation so that runs repeat exactly)
 * @param type       what happened
 * @param at         when it happened (real or virtual time)
 * @param workload   the workload it concerns (never null)
 * @param instanceId the instance, or null for workload-level events
 * @param experiment the chaos experiment id, or null outside experiments
 * @param data       extra facts as text, e.g. {@code from}, {@code to}, {@code reason}, {@code exitCode};
 *                   copied into an unmodifiable sorted map
 */
public record DomainEvent(String id, EventType type, Instant at, String workload, String instanceId,
                          String experiment, Map<String, String> data) {

    /** Version of the event format written to the log. A reader refuses newer versions. */
    public static final int SCHEMA_VERSION = 1;

    public DomainEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(workload, "workload");
        data = Collections.unmodifiableMap(new TreeMap<>(data == null ? Map.of() : data));
    }

    public Optional<String> get(String key) {
        return Optional.ofNullable(data.get(key));
    }

    /** "to" state of a lifecycle event. */
    public Optional<LifecycleState> to() {
        return get("to").map(LifecycleState::valueOf);
    }

    /** "from" state of a lifecycle event. */
    public Optional<LifecycleState> from() {
        return get("from").map(LifecycleState::valueOf);
    }
}
