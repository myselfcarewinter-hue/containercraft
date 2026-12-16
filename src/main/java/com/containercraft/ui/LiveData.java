package com.containercraft.ui;

import com.containercraft.control.OrchestrationService;
import com.containercraft.control.WorkloadView;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.ui.model.FleetSummary;
import com.containercraft.ui.model.History;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps the screens up to date: every {@value #PERIOD_MS} ms (and right after a user action) it reads
 * the service's workloads and metrics on its own background thread, then publishes one
 * {@link Snapshot} on the JavaFX thread. Pages only listen to {@link #snapshot()}; none of them calls
 * the service from the JavaFX thread for display.
 *
 * <p>The {@link History} (for trend lines and the Dashboard chart) holds what this app observed since it
 * opened the current folder; it is cleared when the folder changes.
 */
public final class LiveData {

    /** One reading of the service. */
    public record Snapshot(Instant at, List<WorkloadView> workloads, List<WorkloadMetrics> metrics,
                           FleetSummary summary) {
        public static final Snapshot EMPTY = new Snapshot(Instant.EPOCH, List.of(), List.of(), FleetSummary.EMPTY);
    }

    static final long PERIOD_MS = 2000;
    private static final int HISTORY = 300;                    // 10 minutes at one sample per 2 s

    private final SupervisorConnection connection;
    private final ObjectProperty<Snapshot> snapshot = new SimpleObjectProperty<>(Snapshot.EMPTY);
    private final History history = new History(HISTORY);
    private final AtomicBoolean reading = new AtomicBoolean(false);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "cc-ui-live");
        t.setDaemon(true);
        return t;
    });

    public LiveData(SupervisorConnection connection) {
        this.connection = connection;
        connection.serviceProperty().addListener((obs, was, now) -> {
            history.clear();
            snapshot.set(Snapshot.EMPTY);
            if (now != null) {
                refreshNow();
            }
        });
        timer.scheduleWithFixedDelay(this::read, PERIOD_MS, PERIOD_MS, TimeUnit.MILLISECONDS);
    }

    /** Reads again soon (after a user action), without waiting for the next period. */
    public void refreshNow() {
        timer.execute(this::read);
    }

    private void read() {
        OrchestrationService s = connection.openService();      // volatile; safe off the FX thread
        if (s == null || !reading.compareAndSet(false, true)) {
            return;
        }
        try {
            List<WorkloadView> views = s.list();
            List<WorkloadMetrics> metrics = s.metrics(null);
            Instant at = s.now();
            Snapshot snap = new Snapshot(at, views, metrics, FleetSummary.of(views, metrics));
            BackgroundJobs.onFx(() -> {
                if (connection.service() == s) {                // ignore a reading of a folder just closed
                    history.add(snap.at(), snap.summary());
                    snapshot.set(snap);
                }
            });
        } catch (RuntimeException e) {
            // the service is closing or a workload vanished between list() and metrics(): try next time
        } finally {
            reading.set(false);
        }
    }

    public ReadOnlyObjectProperty<Snapshot> snapshot() {
        return snapshot;
    }

    public Snapshot current() {
        return snapshot.get();
    }

    /** JavaFX thread only. */
    public History history() {
        return history;
    }

    public void shutdown() {
        timer.shutdownNow();
    }
}
