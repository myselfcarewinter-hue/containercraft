package com.containercraft.events;

/**
 * Receives published events (Observer pattern). Called synchronously on the publishing thread, in
 * publish order; a listener must be quick and must not throw (exceptions are caught and reported).
 */
@FunctionalInterface
public interface EventListener {

    void onEvent(DomainEvent event);
}
