package com.containercraft.ui;

import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.concurrent.Task;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Runs slow work (starting the supervisor, replays, comparisons) off the JavaFX application thread,
 * so the window never freezes (spec section 19: "avoid blocking the JavaFX UI thread").
 *
 * <p>The newest running job drives the status bar ({@link #message}, {@link #progress},
 * {@link #busy}) and can be cancelled from there. Results and errors are delivered back on the
 * JavaFX thread. Worker threads are daemons, so they never keep the program alive.
 */
public final class BackgroundJobs {

    /** Work that can report progress and check for cancellation. */
    @FunctionalInterface
    public interface Work<T> {
        T run(Progress progress) throws Exception;
    }

    /** Handed to {@link Work}: report progress, ask whether the user cancelled. */
    public interface Progress {
        void update(String message, double fraction);

        boolean cancelled();
    }

    private final ExecutorService pool;
    private final StringProperty message = new SimpleStringProperty("Ready");
    private final DoubleProperty progress = new SimpleDoubleProperty(0);
    private final BooleanProperty busy = new SimpleBooleanProperty(false);
    private final ObjectProperty<Task<?>> current = new SimpleObjectProperty<>();
    private final AtomicInteger running = new AtomicInteger();

    public BackgroundJobs() {
        AtomicInteger n = new AtomicInteger();
        pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "cc-ui-job-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Starts {@code work} in the background.
     *
     * @param title     shown in the status bar while it runs
     * @param onSuccess called on the JavaFX thread with the result
     * @param onError   called on the JavaFX thread if the work failed (not if it was cancelled)
     */
    public <T> Task<T> run(String title, Work<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                updateMessage(title);
                updateProgress(-1, 1);
                return work.run(new Progress() {
                    @Override
                    public void update(String m, double fraction) {
                        updateMessage(m);
                        updateProgress(fraction < 0 ? -1 : fraction, 1);
                    }

                    @Override
                    public boolean cancelled() {
                        return isCancelled();
                    }
                });
            }
        };
        task.setOnSucceeded(e -> {
            finished(task);
            onSuccess.accept(task.getValue());
        });
        task.setOnFailed(e -> {
            finished(task);
            onError.accept(task.getException());
        });
        task.setOnCancelled(e -> finished(task));
        running.incrementAndGet();
        show(task);
        pool.submit(task);
        return task;
    }

    /**
     * Runs short, frequent work (e.g. reading a log tail every 2 s) in the background without showing
     * it in the status bar. Results and errors come back on the JavaFX thread.
     */
    public <T> void quiet(Work<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        Progress none = new Progress() {
            @Override
            public void update(String message, double fraction) {
            }

            @Override
            public boolean cancelled() {
                return false;
            }
        };
        try {
            pool.submit(() -> {
                try {
                    T result = work.run(none);
                    Platform.runLater(() -> onSuccess.accept(result));
                } catch (Exception e) {
                    Platform.runLater(() -> onError.accept(e));
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // shutting down: nothing to do
        }
    }

    private void show(Task<?> task) {
        current.set(task);
        message.unbind();
        progress.unbind();
        message.bind(task.messageProperty());
        progress.bind(task.progressProperty());
        busy.set(true);
    }

    private void finished(Task<?> task) {
        int left = running.decrementAndGet();
        if (current.get() == task) {
            message.unbind();
            progress.unbind();
            message.set(left > 0 ? "Working..." : "Ready");
            progress.set(0);
            current.set(null);
        }
        busy.set(left > 0);
    }

    /** Cancels the job shown in the status bar (if it supports cancellation). */
    public void cancelCurrent() {
        Task<?> t = current.get();
        if (t != null) {
            t.cancel();
        }
    }

    public ReadOnlyObjectProperty<Task<?>> currentProperty() {
        return current;
    }

    public StringProperty message() {
        return message;
    }

    public DoubleProperty progress() {
        return progress;
    }

    public ReadOnlyBooleanProperty busy() {
        return busy;
    }

    /** Stops accepting jobs; running jobs are interrupted. */
    public void shutdown() {
        pool.shutdownNow();
    }

    /** Runs {@code r} on the JavaFX thread (now if already there). */
    public static void onFx(Runnable r) {
        if (Platform.isFxApplicationThread()) {
            r.run();
        } else {
            Platform.runLater(r);
        }
    }
}
