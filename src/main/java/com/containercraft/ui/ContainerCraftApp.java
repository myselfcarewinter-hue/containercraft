package com.containercraft.ui;

import com.containercraft.control.OrchestrationService;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * The desktop app (spec Module N): the same supervisor as the shell, with screens instead of commands.
 *
 * <p>Start: {@code containercraft gui [--data DIR]}. The data folder is {@code --data}, else the folder
 * used last time, else {@link AppPaths#defaultDataDir()} (cc-data here, or the home folder when installed). Closing the
 * window stops the supervised processes after a confirmation; they are restored at the next start,
 * exactly as after {@code exit} in the shell.
 */
public final class ContainerCraftApp extends Application {

    /**
     * The folder used last time. The installed app keeps its own entry (AppPaths.lastDirKey), so it does
     * not open a development folder of the project-run app (both share the user's Java preferences).
     */
    private static final String LAST_DIR = AppPaths.lastDirKey(AppPaths.appLauncher().isPresent());

    private final Preferences prefs = Preferences.userNodeForPackage(ContainerCraftApp.class);
    private BackgroundJobs jobs;
    private SupervisorConnection connection;
    private LiveData live;
    private boolean closing;

    @Override
    public void start(Stage stage) {
        Fonts.load();                                          // bundled headline font, before any scene
        ThemeManager theme = new ThemeManager();
        theme.apply();
        jobs = new BackgroundJobs();
        Toasts toasts = new Toasts();
        connection = new SupervisorConnection(jobs);
        live = new LiveData(connection);
        AppContext ctx = new AppContext(connection, live, jobs, toasts, theme, getHostServices(), stage);
        MainWindow window = new MainWindow(ctx);

        // 1280 x 800 plus the title bar was taller than a laptop screen's usable area (Windows scaling
        // + taskbar): the title bar and its close button ended up above the screen (hand test). Fit
        // the first size to the screen; snapshot mode keeps 1280 x 800 so review images stay comparable.
        double width = 1280;
        double height = 800;
        if (System.getProperty("cc.snapshots") == null) {
            javafx.geometry.Rectangle2D usable = javafx.stage.Screen.getPrimary().getVisualBounds();
            width = Math.max(780, Math.min(width, usable.getWidth() - 40));
            height = Math.max(560, Math.min(height, usable.getHeight() - 70));   // ~title bar + margin
        }
        Scene scene = new Scene(window.root(), width, height);
        scene.getStylesheets().add(ContainerCraftApp.class.getResource("app.css").toExternalForm());
        window.installShortcuts(scene);
        stage.setScene(scene);
        stage.setTitle("Container Craft");
        for (int size : new int[]{16, 32, 48, 64, 128, 256}) {   // window, taskbar and Alt+Tab icon
            var url = ContainerCraftApp.class.getResource("appicon/app-icon-" + size + ".png");
            if (url != null) {
                stage.getIcons().add(new javafx.scene.image.Image(url.toExternalForm()));
            }
        }
        stage.setMinWidth(780);                                // the layout adapts down to tablet width
        stage.setMinHeight(600);
        stage.setOnCloseRequest(e -> {
            e.consume();
            close(stage, ctx);
        });

        String snapshotDir = System.getProperty("cc.snapshots");
        connection.stateProperty().addListener((obs, was, now) -> {
            if (now == SupervisorConnection.State.FAILED && snapshotDir != null) {
                Snapshots.single(scene, Path.of(snapshotDir).resolve("problem.png"), Platform::exit);
                return;
            }
            if (now == SupervisorConnection.State.SUPERVISING) {
                if (snapshotDir != null) {                     // developer option: render all pages, then quit
                    // -Dcc.snapshots.wait=SECONDS lets live data (charts, trends) build up first.
                    javafx.animation.PauseTransition wait = new javafx.animation.PauseTransition(
                            javafx.util.Duration.seconds(Long.getLong("cc.snapshots.wait", 0)));
                    boolean demo = Boolean.getBoolean("cc.snapshots.demo");
                    wait.setOnFinished(e -> {
                        if (demo) {                            // replay + comparison first, then render
                            window.runSnapshotDemo();
                        }
                        javafx.animation.PauseTransition settle = new javafx.animation.PauseTransition(
                                javafx.util.Duration.seconds(demo ? 15 : 0));
                        settle.setOnFinished(e2 -> Snapshots.run(scene, window, theme, Path.of(snapshotDir),
                                () -> connection.disconnect(Platform::exit)));
                        settle.play();
                    });
                    wait.play();
                    return;
                }
                prefs.put(LAST_DIR, connection.dataDirProperty().get().toString());
                if (!connection.startupNotes().isEmpty()) {
                    toasts.info(String.join("\n", connection.startupNotes()));
                }
            }
        });
        stage.show();
        connection.connect(initialFolder());
    }

    private Path initialFolder() {
        List<String> args = getParameters().getRaw();
        int i = args.indexOf("--data");
        if (i >= 0 && i + 1 < args.size()) {
            return Path.of(args.get(i + 1));
        }
        String last = prefs.get(LAST_DIR, null);
        return last != null ? Path.of(last) : AppPaths.defaultDataDir();   // installed app: in the user's home
    }

    /** Asks before stopping running processes, then stops them in the background and exits. */
    private void close(Stage stage, AppContext ctx) {
        if (closing) {
            return;
        }
        OrchestrationService s = connection.service();
        // From the latest live snapshot (at most 2 s old): the service is never called on the FX thread.
        int running = s == null ? 0 : (int) live.current().workloads().stream().flatMap(w -> w.instances().stream())
                .map(InstanceView::state)
                .filter(st -> st == LifecycleState.RUNNING || st == LifecycleState.UNHEALTHY
                        || st == LifecycleState.STARTING || st == LifecycleState.RESTARTING)
                .count();
        if (running > 0 && !Dialogs.confirm(stage, "Close Container Craft", "Stop " + running + " running process"
                        + (running == 1 ? "" : "es") + " and close?",
                "Closing the app stops every supervised process. They are started again the next time you open "
                        + "this data folder.", "Stop and close", true)) {
            return;
        }
        closing = true;
        if (s == null) {
            Platform.exit();
        } else {
            connection.disconnect(Platform::exit);
        }
    }

    @Override
    public void stop() {
        if (live != null) {
            live.shutdown();
        }
        if (jobs != null) {
            jobs.shutdown();
        }
    }
}
