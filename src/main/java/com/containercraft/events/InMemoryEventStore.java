package com.containercraft.events;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Listener that keeps every event in memory, in publish order. Used by the simulation (which has no
 * data directory) and by tests. {@link #writeTo} saves the events as a normal event log file, so the
 * offline {@code incidents} and {@code replay} commands can read a simulated run.
 *
 * <p>Thread-safe ({@code synchronized}); the simulation uses it from one thread anyway.
 */
public final class InMemoryEventStore implements EventListener {

    private final List<DomainEvent> events = new ArrayList<>();
    private boolean enabled = true;

    @Override
    public synchronized void onEvent(DomainEvent event) {
        if (enabled) {
            events.add(event);
        }
    }

    /** Turns recording on or off (off saves memory in very large simulations). Default: on. */
    public synchronized void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** A copy of all events so far, oldest first. */
    public synchronized List<DomainEvent> events() {
        return Collections.unmodifiableList(new ArrayList<>(events));
    }

    public synchronized int size() {
        return events.size();
    }

    /** Writes all events to a new event log file (it must not exist yet). */
    public synchronized void writeTo(Path file) throws IOException {
        if (java.nio.file.Files.exists(file)) {
            throw new IOException(file + " already exists; choose a new file name");
        }
        try (EventLog log = new EventLog(file, false)) {
            for (DomainEvent e : events) {
                log.append(e);
            }
        }
    }
}
