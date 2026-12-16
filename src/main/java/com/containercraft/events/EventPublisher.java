package com.containercraft.events;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Delivers each event to every subscribed {@link EventListener} (Observer pattern).
 *
 * <p>Delivery is synchronous and in subscription order. {@link #publish} is {@code synchronized}, so
 * events published from different threads (CLI, control thread, process-exit threads) reach all
 * listeners in one global order: the order the event log records. A failing listener is reported
 * and does not stop the others.
 */
public final class EventPublisher {

    private final List<EventListener> listeners = new CopyOnWriteArrayList<>();

    public void subscribe(EventListener listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    public synchronized void publish(DomainEvent event) {
        for (EventListener l : listeners) {
            try {
                l.onEvent(event);
            } catch (RuntimeException e) {
                System.err.println("[containercraft] event listener failed: " + e);
            }
        }
    }
}
