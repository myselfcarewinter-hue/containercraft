package com.containercraft.ui;

import com.containercraft.control.OrchestrationService;
import com.containercraft.control.RestoreReport;
import com.containercraft.events.DomainEvent;
import com.containercraft.persistence.DataDirectoryInUseException;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The desktop app's connection to the supervisor: it owns the {@link OrchestrationService} of one data
 * folder, exactly as the shell does (create, restore, start supervision; close on exit). All slow
 * steps run through {@link BackgroundJobs}; the observable properties change on the JavaFX thread.
 *
 * <p>Events of the service are copied into {@link #events()} (the newest {@value #MAX_EVENTS}) on the
 * JavaFX thread, for the live views.
 */
public final class SupervisorConnection {

    /** What the connection is doing. */
    public enum State {
        DISCONNECTED, STARTING, SUPERVISING, STOPPING, FAILED
    }

    public static final int MAX_EVENTS = 500;

    private final BackgroundJobs jobs;
    private final ObjectProperty<State> state = new SimpleObjectProperty<>(State.DISCONNECTED);
    private final ObjectProperty<OrchestrationService> service = new SimpleObjectProperty<>();
    private final ObjectProperty<Path> dataDir = new SimpleObjectProperty<>();
    private final StringProperty problem = new SimpleStringProperty("");
    private final ObservableList<DomainEvent> events = FXCollections.observableArrayList();
    private final ObservableList<String> startupNotes = FXCollections.observableArrayList();
    private final Thread shutdownHook = new Thread(this::closeQuietly, "cc-gui-shutdown");
    private volatile OrchestrationService open;               // also read by the shutdown hook

    public SupervisorConnection(BackgroundJobs jobs) {
        this.jobs = jobs;
        Runtime.getRuntime().addShutdownHook(shutdownHook);   // a killed window still stops our processes
    }

    /** Closes the current folder (if any), then starts supervising {@code dir}. */
    public void connect(Path dir) {
        Path target = dir.toAbsolutePath().normalize();
        state.set(State.STARTING);
        problem.set("");
        dataDir.set(target);
        jobs.run("Starting the supervisor for " + target.getFileName() + "...", p -> {
            closeQuietly();
            p.update("Restoring saved workloads...", -1);
            OrchestrationService s;
            try {
                s = OrchestrationService.create(target);
            } catch (DataDirectoryInUseException e) {
                throw new StartupProblem(e.getMessage());
            }
            try {
                RestoreReport r = s.restore(true);
                s.startSupervision(OrchestrationService.Settings.DEFAULT);
                open = s;
                return new Started(s, notes(r));
            } catch (IOException e) {
                s.close();                                     // never overwrite a damaged saved state
                throw new StartupProblem("The saved state in this folder cannot be loaded: " + e.getMessage()
                        + " Fix or move the file, or choose another folder.");
            }
        }, started -> {
            events.clear();
            started.service().subscribe(e -> BackgroundJobs.onFx(() -> addEvent(e)));
            startupNotes.setAll(started.notes());
            service.set(started.service());
            state.set(State.SUPERVISING);
        }, error -> {
            service.set(null);
            problem.set(error instanceof StartupProblem ? error.getMessage()
                    : "Unexpected error: " + error);
            state.set(State.FAILED);
        });
    }

    /** Stops all supervised processes and closes the folder, then runs {@code then} on the JavaFX thread. */
    public void disconnect(Runnable then) {
        state.set(State.STOPPING);
        jobs.run("Stopping supervised processes...", p -> {
            closeQuietly();
            return Boolean.TRUE;
        }, ok -> {
            service.set(null);
            state.set(State.DISCONNECTED);
            then.run();
        }, error -> {
            service.set(null);
            state.set(State.DISCONNECTED);
            then.run();
        });
    }

    private synchronized void closeQuietly() {
        OrchestrationService s = open;
        open = null;
        if (s != null) {
            s.close();                                         // idempotent; releases the folder lock
        }
    }

    private void addEvent(DomainEvent e) {
        events.add(e);
        if (events.size() > MAX_EVENTS) {
            events.remove(0, events.size() - MAX_EVENTS);
        }
    }

    private static List<String> notes(RestoreReport r) {
        List<String> n = new ArrayList<>();
        if (!r.workloads().isEmpty()) {
            n.add("Restored workloads: " + String.join(", ", r.workloads()));
        }
        r.orphansStopped().forEach(o -> n.add("Stopped a leftover process from an earlier run: " + o));
        r.warnings().forEach(w -> n.add("Warning: " + w));
        return n;
    }

    private record Started(OrchestrationService service, List<String> notes) {
    }

    /** A startup failure with a message meant for the user. */
    private static final class StartupProblem extends Exception {
        private static final long serialVersionUID = 1L;

        StartupProblem(String message) {
            super(message);
        }
    }

    public ReadOnlyObjectProperty<State> stateProperty() {
        return state;
    }

    public State state() {
        return state.get();
    }

    public ReadOnlyObjectProperty<OrchestrationService> serviceProperty() {
        return service;
    }

    public OrchestrationService service() {
        return service.get();
    }

    /**
     * The open service for background threads (a volatile field, unlike the property); null while no
     * folder is open. May be closed at any moment: callers handle exceptions.
     */
    public OrchestrationService openService() {
        return open;
    }

    public ReadOnlyObjectProperty<Path> dataDirProperty() {
        return dataDir;
    }

    public ReadOnlyStringProperty problemProperty() {
        return problem;
    }

    public ObservableList<DomainEvent> events() {
        return events;
    }

    public ObservableList<String> startupNotes() {
        return startupNotes;
    }
}
