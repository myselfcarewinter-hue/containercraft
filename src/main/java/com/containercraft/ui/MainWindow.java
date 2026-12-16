package com.containercraft.ui;

import atlantafx.base.theme.Styles;
import com.containercraft.events.DomainEvent;
import com.containercraft.ui.components.StatusPill;
import com.containercraft.ui.pages.DashboardPage;
import com.containercraft.ui.pages.DeployDialog;
import com.containercraft.ui.pages.WorkloadsPage;
import com.containercraft.ui.pages.SettingsPage;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;

/**
 * The window frame: sidebar navigation, top bar (page title, data folder, supervisor status, theme),
 * the page area and a status bar (background job with cancel, latest event).
 *
 * <p>While the supervisor is not running (starting, stopping, failed) the page area shows what is
 * happening instead of a page, and the navigation is disabled, so nothing can act on a folder that is
 * not open. Pages are created on first use and kept.
 */
public final class MainWindow {

    private final AppContext ctx;
    private final StackPane root = new StackPane();
    private final BorderPane frame = new BorderPane();
    private final StackPane content = new StackPane();
    private final Map<Page, Node> pages = new EnumMap<>(Page.class);
    private final Map<Page, ToggleButton> navButtons = new EnumMap<>(Page.class);
    private final ToggleGroup nav = new ToggleGroup();
    private final Label title = new Label();
    private final Label subtitle = new Label();
    private final StatusPill pill = new StatusPill();
    private final VBox sidebar;
    private final javafx.beans.binding.BooleanBinding compact;
    private final javafx.beans.binding.BooleanBinding narrowTop;
    private Page current = Page.DASHBOARD;
    private WorkloadsPage workloadsPage;
    private com.containercraft.ui.pages.IncidentsPage incidentsPage;
    private com.containercraft.ui.pages.PolicyPage policyPage;
    private com.containercraft.ui.pages.ChaosLabPage chaosPage;
    private com.containercraft.ui.pages.NodesPage nodesPage;

    /** Window narrower than this: the sidebar shows icons only (labels move into tooltips). */
    private static final double COMPACT_SIDEBAR_BELOW = 1180;
    /** Narrower than this: the top bar drops the page subtitle and shortens its buttons to icons. */
    private static final double COMPACT_TOP_BAR_BELOW = 980;

    public MainWindow(AppContext ctx) {
        this.ctx = ctx;
        ctx.theme().track(root);                               // selects the color tokens in app.css
        compact = root.widthProperty().greaterThan(0).and(root.widthProperty().lessThan(COMPACT_SIDEBAR_BELOW));
        narrowTop = root.widthProperty().greaterThan(0).and(root.widthProperty().lessThan(COMPACT_TOP_BAR_BELOW));
        sidebar = sidebar();
        compact.addListener((o, a, now) -> {
            if (now) {
                sidebar.getStyleClass().add("compact");
            } else {
                sidebar.getStyleClass().remove("compact");
            }
        });
        content.getStyleClass().add("page-area");
        // The sidebar runs the full height; the top bar belongs to the page area only.
        BorderPane main = new BorderPane(content);
        main.setTop(topBar());
        frame.setLeft(sidebar);
        frame.setCenter(main);
        frame.setBottom(statusBar());
        root.getChildren().addAll(frame, ctx.toasts().layer());
        root.getStyleClass().add("app-root");

        ctx.connection().stateProperty().addListener((obs, was, now) -> showState());
        showState();
        select(Page.DASHBOARD);
    }

    public Parent root() {
        return root;
    }

    /** Ctrl+1..8 switch pages, Ctrl+T switches the theme, Ctrl+N opens "Deploy workload". */
    public void installShortcuts(javafx.scene.Scene scene) {
        KeyCode[] digits = {KeyCode.DIGIT1, KeyCode.DIGIT2, KeyCode.DIGIT3, KeyCode.DIGIT4, KeyCode.DIGIT5,
                KeyCode.DIGIT6, KeyCode.DIGIT7, KeyCode.DIGIT8};
        for (Page p : Page.values()) {
            scene.getAccelerators().put(new KeyCodeCombination(digits[p.ordinal()], KeyCombination.SHORTCUT_DOWN), () -> {
                if (!sidebar.isDisabled()) {
                    select(p);
                }
            });
        }
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.T, KeyCombination.SHORTCUT_DOWN), () -> ctx.theme().toggle());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN), () -> {
            if (!sidebar.isDisabled()) {
                DeployDialog.open(ctx);
            }
        });
    }

    /** The node shown in the page area now (for {@link Snapshots}). */
    Node currentPageNode() {
        return content.getChildren().isEmpty() ? null : content.getChildren().get(0);
    }

    public void select(Page page) {
        current = page;
        ToggleButton b = navButtons.get(page);
        if (b != null && !b.isSelected()) {
            b.setSelected(true);
        }
        title.setText(page.title());
        subtitle.setText(page.subtitle());
        if (ctx.connection().state() == SupervisorConnection.State.SUPERVISING) {
            Node next = pages.computeIfAbsent(page, this::createPage);
            boolean changed = content.getChildren().isEmpty() || content.getChildren().get(0) != next;
            content.getChildren().setAll(next);
            if (changed) {
                enter(next);
            }
        }
    }

    /** A short fade-and-rise when a page appears; none with "Reduce motion". */
    private void enter(Node page) {
        if (ctx.theme().reduceMotionProperty().get()) {
            page.setOpacity(1);
            page.setTranslateY(0);
            return;
        }
        javafx.util.Duration d = javafx.util.Duration.millis(180);
        javafx.animation.FadeTransition fade = new javafx.animation.FadeTransition(d, page);
        fade.setFromValue(0);
        fade.setToValue(1);
        javafx.animation.TranslateTransition rise = new javafx.animation.TranslateTransition(d, page);
        rise.setFromY(8);
        rise.setToY(0);
        rise.setInterpolator(javafx.animation.Interpolator.EASE_OUT);
        new javafx.animation.ParallelTransition(fade, rise).play();
    }

    private Node createPage(Page page) {
        Node n = switch (page) {
            case DASHBOARD -> new DashboardPage(ctx, this::openWorkload).node();
            case WORKLOADS -> workloads().node();
            case INCIDENTS -> incidents().node();
            case CHAOS -> chaos().node();
            case NODES -> nodes().node();
            case REPORTS -> new com.containercraft.ui.pages.ReportsPage(ctx).node();
            case POLICY -> policy().node();
            case SETTINGS -> SettingsPage.create(ctx);
        };
        n.getStyleClass().add("page");
        return n;
    }

    private com.containercraft.ui.pages.IncidentsPage incidents() {
        if (incidentsPage == null) {
            incidentsPage = new com.containercraft.ui.pages.IncidentsPage(ctx, this::openPolicy);
        }
        return incidentsPage;
    }

    private com.containercraft.ui.pages.ChaosLabPage chaos() {
        if (chaosPage == null) {
            chaosPage = new com.containercraft.ui.pages.ChaosLabPage(ctx);
        }
        return chaosPage;
    }

    private com.containercraft.ui.pages.NodesPage nodes() {
        if (nodesPage == null) {
            nodesPage = new com.containercraft.ui.pages.NodesPage(ctx);
        }
        return nodesPage;
    }

    private com.containercraft.ui.pages.PolicyPage policy() {
        if (policyPage == null) {
            policyPage = new com.containercraft.ui.pages.PolicyPage(ctx);
        }
        return policyPage;
    }

    /** Shows Policy comparison for one workload and incident (from the Incidents page). */
    private void openPolicy(String workload, String incidentId) {
        select(Page.POLICY);
        policy().preset(workload, incidentId);
    }

    /**
     * Developer option for snapshots ({@code -Dcc.snapshots.demo=true}): replays the selected incident and
     * runs a comparison for the first workload with an incident, so the pages can be reviewed with results.
     * It writes a report and a RECOMMENDATION_MADE event into the (demo) data folder, like the shell would.
     */
    void runSnapshotDemo() {
        chaos().runOne();                                      // simulated: Chaos Lab and Nodes results
        nodes().runCluster();
        nodes().runSchedulers();
        select(Page.INCIDENTS);
        incidents();
        javafx.animation.PauseTransition later = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(2));
        later.setOnFinished(e -> {
            incidentsPage.replaySelected();
            incidentsPage.selectedWorkload().ifPresent(w -> {
                policy().preset(w, null);
                javafx.animation.PauseTransition run = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(1.5));
                run.setOnFinished(e2 -> policyPage.run());
                run.play();
            });
        });
        later.play();
    }

    private WorkloadsPage workloads() {
        if (workloadsPage == null) {
            workloadsPage = new WorkloadsPage(ctx);
        }
        return workloadsPage;
    }

    /** Shows one workload on the Workloads page (from the Dashboard). */
    private void openWorkload(String name) {
        select(Page.WORKLOADS);
        workloads().select(name);
    }

    // ------------------------------------------------------------------ sidebar

    private VBox sidebar() {
        LucideIcon logoIcon = new LucideIcon(Lucide.SHIELD_CHECK, 20);
        StackPane logo = new StackPane(logoIcon);
        logo.getStyleClass().add("brand-logo");
        // The name lights up like a neon sign (components/SignalType); still with "Reduce motion".
        com.containercraft.ui.components.SignalType name = new com.containercraft.ui.components.SignalType("Container Craft");
        name.getStyleClass().add("brand-name");
        name.animatedProperty().bind(ctx.theme().reduceMotionProperty().not());
        VBox brandText = new VBox(0, name);
        brandText.setAlignment(Pos.CENTER_LEFT);
        hideWhenCompact(brandText);
        HBox brand = new HBox(10, logo, brandText);
        brand.setAlignment(Pos.CENTER_LEFT);
        brand.getStyleClass().add("brand");

        VBox items = new VBox(2);
        items.getChildren().add(section("OPERATE"));
        for (Page p : new Page[]{Page.DASHBOARD, Page.WORKLOADS, Page.NODES}) {
            items.getChildren().add(navItem(p));
        }
        items.getChildren().add(section("ANALYZE"));
        for (Page p : new Page[]{Page.CHAOS, Page.INCIDENTS, Page.POLICY, Page.REPORTS}) {
            items.getChildren().add(navItem(p));
        }
        Region push = new Region();
        VBox.setVgrow(push, Priority.ALWAYS);
        VBox box = new VBox(4, brand, items, push, navItem(Page.SETTINGS));
        box.getStyleClass().add("sidebar");
        return box;
    }

    private Label section(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("nav-section");
        l.visibleProperty().bind(compact.not());              // compact: an empty gap keeps the groups apart
        return l;
    }

    private void hideWhenCompact(Node n) {
        n.visibleProperty().bind(compact.not());
        n.managedProperty().bind(compact.not());
    }

    private ToggleButton navItem(Page p) {
        LucideIcon icon = new LucideIcon(p.icon(), 17);
        icon.getStyleClass().add("nav-icon");
        Label text = new Label(p.title());
        text.getStyleClass().add("nav-label");
        Label key = new Label(p.shortcut());
        key.getStyleClass().add("nav-key");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        hideWhenCompact(text);
        hideWhenCompact(gap);
        hideWhenCompact(key);
        HBox graphic = new HBox(10, icon, text, gap, key);
        graphic.setAlignment(Pos.CENTER_LEFT);
        ToggleButton b = new ToggleButton();
        b.setGraphic(graphic);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setToggleGroup(nav);
        b.getStyleClass().add("nav-item");
        b.setTooltip(new Tooltip(p.title() + " (" + p.shortcut() + ")"));
        b.setOnAction(e -> {
            if (!b.isSelected()) {
                b.setSelected(true);                           // the current page stays selected
            }
            select(p);
        });
        navButtons.put(p, b);
        return b;
    }

    // ------------------------------------------------------------------ top bar

    private Node topBar() {
        title.getStyleClass().add("page-title");
        subtitle.getStyleClass().add("page-subtitle");
        subtitle.visibleProperty().bind(narrowTop.not());
        subtitle.managedProperty().bind(narrowTop.not());
        title.setMinWidth(Region.USE_PREF_SIZE);
        VBox heading = new VBox(2, title, subtitle);
        heading.setMinWidth(0);

        Button folder = new Button();
        folder.setGraphic(new LucideIcon(Lucide.FOLDER));
        folder.getStyleClass().addAll(Styles.FLAT, "folder-chip");
        folder.textProperty().bind(Bindings.createStringBinding(() -> {
            Path d = ctx.connection().dataDirProperty().get();
            return d == null ? "No folder" : d.getFileName().toString();
        }, ctx.connection().dataDirProperty()));
        Tooltip folderTip = new Tooltip();
        folderTip.textProperty().bind(Bindings.createStringBinding(() -> {
            Path d = ctx.connection().dataDirProperty().get();
            return d == null ? "" : "Data folder: " + d + "\nClick for settings";
        }, ctx.connection().dataDirProperty()));
        folder.setTooltip(folderTip);
        folder.setOnAction(e -> {
            if (!sidebar.isDisabled()) {
                select(Page.SETTINGS);
            }
        });

        Button theme = new Button();
        theme.getStyleClass().addAll(Styles.BUTTON_ICON, Styles.FLAT);
        Runnable themeIcon = () -> {
            boolean dark = ctx.theme().darkProperty().get();
            theme.setGraphic(new LucideIcon(dark ? Lucide.SUN : Lucide.MOON));
            theme.setTooltip(new Tooltip(dark ? "Switch to light theme (Ctrl+T)" : "Switch to dark theme (Ctrl+T)"));
        };
        ctx.theme().darkProperty().addListener((o, a, b) -> themeIcon.run());
        themeIcon.run();
        theme.setOnAction(e -> ctx.theme().toggle());

        Button deploy = new Button("Deploy", new LucideIcon(Lucide.PLUS));
        deploy.getStyleClass().addAll(Styles.ACCENT, "top-deploy");
        deploy.setTooltip(new Tooltip("Deploy a new workload (Ctrl+N)"));
        deploy.disableProperty().bind(sidebar.disableProperty());
        deploy.setOnAction(e -> DeployDialog.open(ctx));

        // Narrow window: the folder chip and Deploy show their icon only (tooltips keep the words).
        folder.contentDisplayProperty().bind(Bindings.when(narrowTop)
                .then(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY).otherwise(javafx.scene.control.ContentDisplay.LEFT));
        deploy.contentDisplayProperty().bind(Bindings.when(narrowTop)
                .then(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY).otherwise(javafx.scene.control.ContentDisplay.LEFT));
        HBox status = new HBox(4, folder, pill);
        status.setAlignment(Pos.CENTER_LEFT);
        status.getStyleClass().add("top-status");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox bar = new HBox(12, heading, gap, status, theme, deploy);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("top-bar");
        return bar;
    }

    // ------------------------------------------------------------------ status bar

    private Node statusBar() {
        ProgressBar progress = new ProgressBar();
        progress.setPrefWidth(120);
        progress.progressProperty().bind(ctx.jobs().progress());
        progress.visibleProperty().bind(ctx.jobs().busy());
        progress.managedProperty().bind(ctx.jobs().busy());
        progress.getStyleClass().add(Styles.SMALL);

        Label job = new Label();
        job.textProperty().bind(ctx.jobs().message());
        Button cancel = new Button("Cancel");
        cancel.getStyleClass().addAll(Styles.SMALL, Styles.FLAT);
        cancel.visibleProperty().bind(ctx.jobs().busy());
        cancel.managedProperty().bind(ctx.jobs().busy());
        cancel.setOnAction(e -> ctx.jobs().cancelCurrent());

        Label last = new Label("No events yet");
        last.getStyleClass().add("status-event");
        ctx.connection().events().addListener((ListChangeListener<DomainEvent>) c -> {
            var list = ctx.connection().events();
            if (list.isEmpty()) {
                last.setText("No events yet");
            } else {
                DomainEvent e = list.get(list.size() - 1);
                last.setText(Format.time(e.at()) + "  " + Format.event(e));
            }
        });
        last.setMaxWidth(560);

        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox bar = new HBox(10, progress, job, cancel, gap, new LucideIcon(Lucide.ACTIVITY, 13), last);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("status-bar");
        return bar;
    }

    // ------------------------------------------------------------------ supervisor states

    private void showState() {
        SupervisorConnection.State s = ctx.connection().state();
        boolean ready = s == SupervisorConnection.State.SUPERVISING;
        sidebar.setDisable(!ready);
        switch (s) {
            case SUPERVISING -> {
                pill.set(StatusPill.Kind.GOOD, "Supervising");
                select(current);
            }
            case STARTING -> {
                pill.set(StatusPill.Kind.BUSY, "Starting");
                content.getChildren().setAll(busyScreen("Starting the supervisor",
                        "Opening the data folder and restoring the saved workloads..."));
            }
            case STOPPING -> {
                pill.set(StatusPill.Kind.BUSY, "Stopping");
                content.getChildren().setAll(busyScreen("Stopping supervised processes",
                        "They are started again the next time this folder is opened."));
            }
            case DISCONNECTED -> {
                pill.set(StatusPill.Kind.IDLE, "Not supervising");
                content.getChildren().clear();
            }
            case FAILED -> {
                pill.set(StatusPill.Kind.BAD, "Problem");
                content.getChildren().setAll(problemScreen(ctx.connection().problemProperty().get()));
            }
        }
    }

    private static Node busyScreen(String heading, String text) {
        ProgressIndicator spin = new ProgressIndicator();
        spin.setPrefSize(44, 44);
        Label h = new Label(heading);
        h.getStyleClass().add(Styles.TITLE_3);
        Label t = new Label(text);
        t.getStyleClass().add(Styles.TEXT_MUTED);
        VBox box = new VBox(14, spin, h, t);
        box.setAlignment(Pos.CENTER);
        return box;
    }

    private Node problemScreen(String problem) {
        LucideIcon icon = new LucideIcon(Lucide.ALERT_TRIANGLE, 36);
        icon.getStyleClass().add("problem-icon");
        StackPane badge = new StackPane(icon);
        badge.getStyleClass().add("problem-badge");
        Label h = new Label("The supervisor could not start");
        h.getStyleClass().add(Styles.TITLE_3);
        Label t = new Label(problem);
        t.setWrapText(true);
        t.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        t.setMaxWidth(560);
        t.getStyleClass().add(Styles.TEXT_MUTED);
        t.setStyle("-fx-text-alignment: center;");

        Button other = new Button("Choose another folder...", new LucideIcon(Lucide.FOLDER));
        other.getStyleClass().add(Styles.ACCENT);
        other.setDefaultButton(true);
        other.setOnAction(e -> SettingsPage.chooseFolder(ctx));
        Button retry = new Button("Try again", new LucideIcon(Lucide.REFRESH_CW));
        retry.setOnAction(e -> {
            Path d = ctx.connection().dataDirProperty().get();
            if (d != null) {
                ctx.connection().connect(d);
            }
        });
        Button quit = new Button("Quit");
        quit.getStyleClass().add(Styles.FLAT);
        quit.setOnAction(e -> Platform.exit());
        HBox buttons = new HBox(10, other, retry, quit);
        buttons.setAlignment(Pos.CENTER);

        VBox box = new VBox(14, badge, h, t, buttons);
        box.setAlignment(Pos.CENTER);
        box.setPadding(new Insets(24));
        return box;
    }
}
