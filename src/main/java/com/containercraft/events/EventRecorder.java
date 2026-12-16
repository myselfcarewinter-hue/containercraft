package com.containercraft.events;

import java.io.IOException;
import java.util.Objects;

/**
 * Listener that writes every published event to the {@link EventLog} (spec: "EventRecorder").
 *
 * <p>A failed write is reported on stderr and counted, but does not stop supervision: keeping
 * processes running matters more than recording them. The shell shows the count.
 */
public final class EventRecorder implements EventListener {

    private final EventLog log;
    private volatile long failures;
    private volatile long afterClose;
    private volatile String lastError = "";

    public EventRecorder(EventLog log) {
        this.log = Objects.requireNonNull(log);
    }

    @Override
    public void onEvent(DomainEvent event) {
        try {
            log.append(event);
        } catch (EventLog.ClosedException e) {
            // A late callback after shutdown (the log is closed last): not a write failure; one note only.
            if (afterClose++ == 0) {
                System.err.println("[containercraft] event " + event.type() + " arrived after the event log was "
                        + "closed and was not recorded (later ones are counted silently)");
            }
        } catch (IOException e) {
            failures++;
            lastError = e.getMessage() != null ? e.getMessage() : e.toString();
            System.err.println("[containercraft] could not write event " + event.type() + " to "
                    + log.file() + ": " + lastError);
        }
    }

    /** Events that arrived after the log was closed (not recorded, not counted as failures). */
    public long afterClose() {
        return afterClose;
    }

    /** Number of events that could not be written. */
    public long failures() {
        return failures;
    }

    public String lastError() {
        return lastError;
    }
}
