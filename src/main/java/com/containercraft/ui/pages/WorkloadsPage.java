package com.containercraft.ui.pages;

import atlantafx.base.controls.CustomTextField;
import atlantafx.base.theme.Styles;
import com.containercraft.control.WorkloadView;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.model.InstanceView;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.Format;
import com.containercraft.ui.LiveData;
import com.containercraft.ui.WorkloadActions;
import com.containercraft.ui.components.EmptyState;
import com.containercraft.ui.components.EventTimeline;
import com.containercraft.ui.components.StatusPill;
import com.containercraft.ui.model.WorkloadStatus;
import com.containercraft.util.Durations;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Workloads: the list of deployed workloads on the left (filterable), and the selected one on the
 * right with its actions (start, stop, restart, scale, restart strategy, remove) and tabs for its
 * instances, logs, events and configuration. Refreshed from {@link LiveData}; actions go through
 * {@link WorkloadActions} (confirmation, background thread, message).
 */
public final class WorkloadsPage {

    private static final int LOG_LINES = 300;

    private final AppContext ctx;
    private final WorkloadActions actions;
    private final ObservableList<WorkloadView> rows = FXCollections.observableArrayList();
    private final TableView<WorkloadView> table = new TableView<>(rows);
    private final CustomTextField filter = new CustomTextField();
    private final StackPane detailHolder = new StackPane();
    private final StackPane root = new StackPane();
    private Map<String, WorkloadMetrics> metrics = Map.of();
    private String selected;
    private boolean updating;

    // Detail widgets (one set, refilled for the selected workload).
    private final Label dName = new Label();
    private final StatusPill dPill = new StatusPill();
    private final Label dCommand = new Label();
    private final Button bStart = new Button("Start", new LucideIcon(Lucide.PLAY));
    private final Button bStop = new Button("Stop", new LucideIcon(Lucide.SQUARE));
    private final Button bRestart = new Button("Restart", new LucideIcon(Lucide.ROTATE_CW));
    private final Button bRemove = new Button("Remove", new LucideIcon(Lucide.TRASH));
    private final Spinner<Integer> scale = new Spinner<>(0, 50, 1);
    private final ComboBox<String> strategy = new ComboBox<>();
    private final TableView<InstanceView> instances = new TableView<>();
    private final Label emptyInstances = new Label("No instances (scaled to 0).");
    private final Label emptyList = new Label("No workloads. Press Deploy to add one.");
    private final ComboBox<String> logInstance = new ComboBox<>();
    private final ToggleButton outBtn = new ToggleButton("stdout");
    private final ToggleButton errBtn = new ToggleButton("stderr");
    private final TextArea log = new TextArea();
    private final Label logInfo = new Label();
    private final EventTimeline events;
    private final GridPane config = new GridPane();
    private final TabPane tabs = new TabPane();
    private final Tab logsTab = new Tab("Logs");
    private final ToggleButton follow = new ToggleButton("Follow", new LucideIcon(Lucide.ARROW_DOWN_TO_LINE));
    private Node detailView;
    private VBox detailBox;
    /** Page narrower than this: the workload list sits above the detail. */
    private static final double STACK_BELOW = 900;
    private final Timeline logTimer = new Timeline(new KeyFrame(Duration.seconds(2), e -> readLog()));

    public WorkloadsPage(AppContext ctx) {
        this.ctx = ctx;
        this.actions = new WorkloadActions(ctx);
        this.events = new EventTimeline(ctx.connection().events(), 200);

        BorderPane list = new BorderPane(table);
        list.setTop(toolbar());
        BorderPane.setMargin(table, new Insets(12, 0, 0, 0));
        list.getStyleClass().addAll("panel", "compact-card");                     // the list is a card, like the detail
        buildTable();

        detailView = detail();
        detailHolder.getChildren().setAll(detailView);
        SplitPane split = new SplitPane(list, detailHolder);
        split.setOrientation(Orientation.HORIZONTAL);
        split.setDividerPositions(0.40);
        split.getStyleClass().add("workloads-split");
        SplitPane.setResizableWithParent(list, false);
        // Responsive: on a narrow page the list goes above the detail instead of beside it.
        root.widthProperty().addListener((o, a, w) -> {
            Orientation want = w.doubleValue() < STACK_BELOW ? Orientation.VERTICAL : Orientation.HORIZONTAL;
            if (split.getOrientation() != want) {
                split.setOrientation(want);
                split.setDividerPositions(want == Orientation.VERTICAL ? 0.34 : 0.40);
                SplitPane.setResizableWithParent(list, want == Orientation.VERTICAL);
                detailBox.setPadding(want == Orientation.VERTICAL ? new Insets(16, 0, 0, 0) : new Insets(0, 0, 0, 16));
            }
        });

        root.getChildren().setAll(split);
        ctx.live().snapshot().addListener((o, a, s) -> show(s));
        show(ctx.live().current());

        logTimer.setCycleCount(Timeline.INDEFINITE);
        root.sceneProperty().addListener((o, a, s) -> updateLogTimer());
        tabs.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> updateLogTimer());
    }

    public Node node() {
        return root;
    }

    /** Selects a workload by name (from the Dashboard). */
    public void select(String name) {
        filter.clear();
        selected = name;
        rows.stream().filter(v -> v.name().equals(name)).findFirst()
                .ifPresent(v -> table.getSelectionModel().select(v));
        fillDetail();
    }

    // ------------------------------------------------------------------ list

    private Node toolbar() {
        filter.setPromptText("Filter by name or command");
        filter.setLeft(new LucideIcon(Lucide.SEARCH));
        filter.textProperty().addListener((o, a, b) -> show(ctx.live().current()));
        HBox.setHgrow(filter, Priority.ALWAYS);
        Button deploy = new Button(null, new LucideIcon(Lucide.PLUS));   // icon only: the top bar has the labelled one
        deploy.getStyleClass().addAll(Styles.ACCENT, Styles.BUTTON_ICON);
        deploy.setTooltip(new Tooltip("Deploy a new workload (Ctrl+N)"));
        deploy.setOnAction(e -> DeployDialog.open(ctx));
        Button refresh = new Button(null, new LucideIcon(Lucide.REFRESH_CW));
        refresh.getStyleClass().add(Styles.BUTTON_ICON);
        refresh.setTooltip(new Tooltip("Refresh now (the list also updates every 2 seconds)"));
        refresh.setOnAction(e -> ctx.live().refreshNow());
        HBox bar = new HBox(8, filter, refresh, deploy);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private void buildTable() {
        TableColumn<WorkloadView, String> name = new TableColumn<>("Workload");
        name.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().name()));
        name.setPrefWidth(150);
        TableColumn<WorkloadView, WorkloadView> status = new TableColumn<>("Status");
        status.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        status.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(WorkloadView v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || v == null) {
                    setGraphic(null);
                    return;
                }
                WorkloadStatus st = WorkloadStatus.of(v);
                StatusPill p = new StatusPill();
                p.set(StatusPill.Kind.valueOf(st.level().name()), st.label());
                setGraphic(p);
            }
        });
        status.setPrefWidth(120);
        TableColumn<WorkloadView, String> count = new TableColumn<>("Up");
        count.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().running() + " / "
                + c.getValue().config().desiredInstances()));
        count.setPrefWidth(80);
        TableColumn<WorkloadView, String> restarts = new TableColumn<>("Restarts");
        restarts.setCellValueFactory(c -> new ReadOnlyStringWrapper(Optional.ofNullable(metrics.get(c.getValue().name()))
                .map(m -> Integer.toString(m.restarts())).orElse("-")));
        restarts.setPrefWidth(80);
        name.setMinWidth(80);
        status.setMinWidth(124);
        count.setMinWidth(70);
        restarts.setMinWidth(74);
        table.getColumns().setAll(List.of(name, status, count, restarts));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getStyleClass().addAll(Styles.STRIPED, "workload-table");
        emptyList.getStyleClass().add(Styles.TEXT_MUTED);
        table.setPlaceholder(emptyList);
        table.getSelectionModel().selectedItemProperty().addListener((o, a, v) -> {
            if (!updating && v != null) {
                selected = v.name();
                fillDetail();
            }
        });
    }

    private void show(LiveData.Snapshot snap) {
        metrics = snap.metrics().stream()
                .collect(Collectors.toMap(WorkloadMetrics::workload, Function.identity(), (a, b) -> b));
        String q = filter.getText().trim().toLowerCase(Locale.ROOT);
        List<WorkloadView> visible = snap.workloads().stream()
                .filter(v -> q.isEmpty() || v.name().toLowerCase(Locale.ROOT).contains(q)
                        || String.join(" ", v.config().command()).toLowerCase(Locale.ROOT).contains(q))
                .toList();
        emptyList.setText(snap.workloads().isEmpty() ? "No workloads. Press Deploy to add one."
                : "No workload matches \"" + filter.getText().trim() + "\".");
        updating = true;                                       // keep the selection while the rows are replaced
        try {
            rows.setAll(visible);
            if (selected == null && !visible.isEmpty()) {
                selected = visible.get(0).name();
            }
            visible.stream().filter(v -> v.name().equals(selected)).findFirst()
                    .ifPresentOrElse(v -> table.getSelectionModel().select(v), () -> table.getSelectionModel().clearSelection());
        } finally {
            updating = false;
        }
        fillDetail();
    }

    private Optional<WorkloadView> current() {
        return ctx.live().current().workloads().stream().filter(v -> v.name().equals(selected)).findFirst();
    }

    // ------------------------------------------------------------------ detail

    private Node detail() {
        dName.getStyleClass().add("detail-title");
        dCommand.getStyleClass().addAll("mono", Styles.TEXT_MUTED);
        dCommand.setWrapText(true);
        dCommand.setMinHeight(Region.USE_PREF_SIZE);
        HBox title = new HBox(10, dName, dPill);
        title.setAlignment(Pos.CENTER_LEFT);

        bStart.setOnAction(e -> actions.start(selected));
        bStop.setOnAction(e -> actions.stop(selected));
        bRestart.setOnAction(e -> actions.restart(selected));
        bRemove.getStyleClass().addAll(Styles.DANGER, Styles.FLAT);
        bRemove.setOnAction(e -> current().ifPresent(v -> actions.remove(v.name(), v.instances().size())));
        bStart.getStyleClass().add(Styles.SUCCESS);
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox actionBar = new HBox(8, bStart, bStop, bRestart, gap, bRemove);
        actionBar.setAlignment(Pos.CENTER_LEFT);

        scale.setEditable(true);
        scale.setPrefWidth(96);
        Button applyScale = new Button("Apply");
        applyScale.setOnAction(e -> current().ifPresent(v -> {
            commitSpinner(scale);
            actions.scale(v.name(), v.config().desiredInstances(), scale.getValue());
        }));
        strategy.getItems().setAll(DeployDialog.STRATEGIES);
        strategy.setEditable(true);
        strategy.setPrefWidth(320);
        HBox.setHgrow(strategy, Priority.ALWAYS);
        Button applyStrategy = new Button("Apply");
        applyStrategy.setOnAction(e -> {
            String s = strategy.getEditor().getText();
            current().ifPresent(v -> {
                if (s != null && !s.isBlank() && !s.trim().equals(v.config().restartStrategy())) {
                    actions.setStrategy(v.name(), s);
                }
            });
        });
        GridPane controls = new GridPane();
        controls.setHgap(10);
        controls.setVgap(10);
        controls.addRow(0, fieldLabel("Instances"), new HBox(8, scale, applyScale));
        HBox stratRow = new HBox(8, strategy, applyStrategy);
        controls.addRow(1, fieldLabel("Restart strategy"), stratRow);
        GridPane.setHgrow(stratRow, Priority.ALWAYS);
        Label stratHelp = new Label("A new strategy applies from the next failure; running instances keep running.");
        stratHelp.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        controls.add(stratHelp, 1, 2);

        VBox head = new VBox(12, title, dCommand, actionBar, controls);
        head.getStyleClass().add("panel");
        head.setMinHeight(Region.USE_PREF_SIZE);

        buildInstances();
        Tab instTab = new Tab("Instances", instances);
        logsTab.setContent(logsView());
        Tab evTab = new Tab("Events", events);
        ScrollPane cfgScroll = new ScrollPane(config);
        cfgScroll.setFitToWidth(true);
        cfgScroll.getStyleClass().add("page-scroll");
        Tab cfgTab = new Tab("Configuration", cfgScroll);
        tabs.getTabs().setAll(instTab, logsTab, evTab, cfgTab);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getStyleClass().add("detail-tabs");
        VBox tabsCard = new VBox(tabs);                        // the tabs live in a card too
        tabsCard.getStyleClass().addAll("panel", "compact-card");
        VBox.setVgrow(tabs, Priority.ALWAYS);
        VBox.setVgrow(tabsCard, Priority.ALWAYS);

        detailBox = new VBox(14, head, tabsCard);
        detailBox.setPadding(new Insets(0, 0, 0, 16));
        return detailBox;
    }

    private static Label fieldLabel(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("field-label");
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    private static void commitSpinner(Spinner<Integer> s) {
        try {
            s.getValueFactory().setValue(Integer.parseInt(s.getEditor().getText().trim()));
        } catch (NumberFormatException e) {
            s.getEditor().setText(Integer.toString(s.getValue()));
        }
    }

    private void buildInstances() {
        TableColumn<InstanceView, String> id = new TableColumn<>("Instance");
        id.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().instanceId()));
        TableColumn<InstanceView, InstanceView> state = new TableColumn<>("State");
        state.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        state.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(InstanceView v, boolean empty) {
                super.updateItem(v, empty);
                setGraphic(empty || v == null ? null : StatusPill.of(v.state()));
            }
        });
        state.setPrefWidth(130);
        TableColumn<InstanceView, String> pid = new TableColumn<>("PID");
        pid.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().pid() < 0 ? "-" : Long.toString(c.getValue().pid())));
        TableColumn<InstanceView, String> up = new TableColumn<>("Uptime");
        up.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().uptime() == null ? "-"
                : c.getValue().uptime().toSeconds() < 1 ? "<1s"
                : Durations.format(c.getValue().uptime().truncatedTo(java.time.temporal.ChronoUnit.SECONDS))));
        TableColumn<InstanceView, String> restarts = new TableColumn<>("Restarts");
        restarts.setCellValueFactory(c -> new ReadOnlyStringWrapper(Integer.toString(c.getValue().restarts())));
        TableColumn<InstanceView, String> exit = new TableColumn<>("Exit");
        exit.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().lastExitCode() == null ? "-"
                : Integer.toString(c.getValue().lastExitCode())));
        TableColumn<InstanceView, String> strat = new TableColumn<>("Strategy state");
        strat.setCellValueFactory(c -> {
            InstanceView v = c.getValue();
            String s = v.strategyState();
            if (v.nextRetryAt() != null) {
                s += (s.isEmpty() ? "" : " · ") + "retry " + Format.time(v.nextRetryAt());
            }
            if (s.isEmpty()) {
                s = "-";
            }
            return new ReadOnlyStringWrapper(s);
        });
        id.setMinWidth(76);
        state.setMinWidth(112);
        pid.setMinWidth(60);
        up.setMinWidth(64);
        restarts.setMinWidth(76);
        exit.setMinWidth(44);
        strat.setMinWidth(104);
        instances.getColumns().setAll(List.of(id, state, pid, up, restarts, exit, strat));
        instances.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        emptyInstances.getStyleClass().add(Styles.TEXT_MUTED);
        emptyInstances.setWrapText(true);
        instances.setPlaceholder(emptyInstances);
    }

    private Node logsView() {
        ToggleGroup g = new ToggleGroup();
        outBtn.setToggleGroup(g);
        errBtn.setToggleGroup(g);
        outBtn.setSelected(true);
        outBtn.getStyleClass().add(Styles.LEFT_PILL);
        errBtn.getStyleClass().add(Styles.RIGHT_PILL);
        g.selectedToggleProperty().addListener((o, a, b) -> {
            if (b == null) {
                a.setSelected(true);                           // one of the two is always selected
            } else {
                readLog();
            }
        });
        logInstance.setPromptText("Instance");
        logInstance.valueProperty().addListener((o, a, b) -> readLog());
        Button open = new Button(null, new LucideIcon(Lucide.EXTERNAL_LINK));   // icon only: room for the rest
        open.getStyleClass().addAll(Styles.BUTTON_ICON, Styles.FLAT);
        open.setTooltip(new Tooltip("Open the log file"));
        open.setOnAction(e -> logFile().ifPresent(p -> ctx.host().showDocument(p.toUri().toString())));
        logInfo.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        follow.setSelected(true);
        follow.setTooltip(new Tooltip("Keep showing the newest lines"));
        follow.selectedProperty().addListener((o, a, b) -> {
            if (b) {
                log.setScrollTop(Double.MAX_VALUE);
            }
        });
        // Controls keep their natural width; only the info text may shorten on a narrow pane
        // (found by hand-testing the installed app: everything was squeezed to "std...", "F...").
        logInstance.setMinWidth(110);
        for (javafx.scene.control.Control c : List.of(outBtn, errBtn, follow, open)) {
            c.setMinWidth(Region.USE_PREF_SIZE);
        }
        logInfo.setMinWidth(0);
        HBox.setHgrow(logInfo, Priority.SOMETIMES);
        HBox bar = new HBox(8, logInstance, new HBox(outBtn, errBtn), follow, gap, logInfo, open);
        bar.setAlignment(Pos.CENTER_LEFT);
        log.setEditable(false);
        log.setWrapText(false);
        log.getStyleClass().addAll("mono", "log-view");
        VBox.setVgrow(log, Priority.ALWAYS);
        VBox box = new VBox(8, bar, log);
        box.setPadding(new Insets(10, 0, 0, 0));
        return box;
    }

    private Optional<Path> logFile() {
        var s = ctx.connection().service();
        String inst = logInstance.getValue();
        if (s == null || selected == null || inst == null) {
            return Optional.empty();
        }
        return Optional.of(s.logFile(selected, inst, errBtn.isSelected()));
    }

    private void updateLogTimer() {
        boolean on = root.getScene() != null && tabs.getSelectionModel().getSelectedItem() == logsTab;
        if (on) {
            readLog();
            logTimer.play();
        } else {
            logTimer.stop();
        }
    }

    private void readLog() {
        String workload = selected;
        String inst = logInstance.getValue();
        boolean stderr = errBtn.isSelected();
        if (workload == null || inst == null) {
            log.clear();
            logInfo.setText("");
            return;
        }
        ctx.jobs().quiet(p -> {
            var s = ctx.connection().openService();
            return s == null ? List.<String>of() : s.logs(workload, inst, LOG_LINES, stderr);
        }, lines -> {
            if (!Objects.equals(workload, selected) || !Objects.equals(inst, logInstance.getValue())
                    || stderr != errBtn.isSelected()) {
                return;                                        // the user switched meanwhile
            }
            String text = String.join("\n", lines);
            if (!text.equals(log.getText())) {
                double top = log.getScrollTop();
                log.setText(text);
                // Scroll after the next layout: right after setText the TextArea still has the old
                // content height, so the scroll was clamped and Follow stayed at the top (hand test).
                javafx.application.Platform.runLater(() -> {
                    if (!follow.isSelected()) {
                        log.setScrollTop(top);
                    } else {
                        log.positionCaret(log.getLength());
                        log.setScrollTop(Double.MAX_VALUE);
                    }
                });
            }
            logInfo.setText(lines.isEmpty() ? "Empty so far" : "Last " + lines.size() + " lines · updates every 2 s");
        }, err -> {
            log.setText("");
            logInfo.setText("No log yet: " + err.getMessage());
        });
    }

    private void fillDetail() {
        Optional<WorkloadView> ov = current();
        if (ov.isEmpty()) {
            detailHolder.getChildren().setAll(new EmptyState(Lucide.LAYERS,
                    ctx.live().current().workloads().isEmpty() ? "No workloads yet" : "Select a workload",
                    ctx.live().current().workloads().isEmpty()
                            ? "Deploy a program and Container Craft keeps it running. Try one of the examples in the Deploy dialog."
                            : "Pick a workload in the list to see its instances, logs and events.",
                    List.of()));
            return;
        }
        if (detailHolder.getChildren().size() != 1 || detailHolder.getChildren().get(0) != detailView) {
            detailHolder.getChildren().setAll(detailView);
        }
        WorkloadView v = ov.get();
        boolean changedWorkload = !v.name().equals(dName.getText());
        dName.setText(v.name());
        WorkloadStatus st = WorkloadStatus.of(v);
        dPill.set(StatusPill.Kind.valueOf(st.level().name()), st.label());
        dCommand.setText(String.join(" ", v.config().command()));
        bStop.setDisable(v.stopped());
        bStart.setDisable(!v.stopped() && v.instances().stream().noneMatch(i -> i.state().isDown())
                && v.instances().size() >= v.config().desiredInstances());
        if (changedWorkload || !scale.isFocused() && !scale.getEditor().isFocused()) {
            scale.getValueFactory().setValue(v.config().desiredInstances());
        }
        if (changedWorkload || !strategy.isFocused() && !strategy.getEditor().isFocused()) {
            strategy.getEditor().setText(v.config().restartStrategy());
            strategy.setValue(v.config().restartStrategy());
        }
        instances.getItems().setAll(v.instances());
        emptyInstances.setText(v.stopped() ? "No instances: the workload is stopped. Start creates them again."
                : "No instances (scaled to 0).");

        List<String> ids = v.instances().stream().map(InstanceView::instanceId).toList();
        if (!logInstance.getItems().equals(ids)) {
            String keep = logInstance.getValue();
            logInstance.getItems().setAll(ids);
            logInstance.setValue(ids.contains(keep) ? keep : ids.isEmpty() ? null : ids.get(0));
        }
        if (changedWorkload) {
            String name = v.name();
            events.setFilter(e -> name.equals(e.workload()));
            log.clear();
            readLog();
        }
        fillConfig(v);
    }

    private void fillConfig(WorkloadView v) {
        var c = v.config();
        config.getChildren().clear();
        config.setHgap(16);
        config.setVgap(8);
        config.setPadding(new Insets(12, 4, 12, 4));
        int r = 0;
        r = cfg(r, "Command", String.join(" ", c.command()));
        r = cfg(r, "Working folder", c.workingDirectory().map(Path::toString).orElse("(current folder)"));
        r = cfg(r, "Instances", Integer.toString(c.desiredInstances()));
        r = cfg(r, "Restart strategy", c.restartStrategy());
        r = cfg(r, "Health check", c.healthCheck().spec());
        r = cfg(r, "Stop grace period", Durations.format(c.stopGracePeriod()));
        r = cfg(r, "Environment", c.environment().isEmpty() ? "(none)" : c.environment().entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("\n")));
        r = cfg(r, "Simulated size", c.resources().cpuMillicores() + " millicores, " + c.resources().memoryMb()
                + " MB (estimates for the simulation, not enforced)");
        cfg(r, "Stopped by you", v.stopped() ? "yes: stays down until started" : "no");
    }

    private int cfg(int row, String key, String value) {
        Label k = fieldLabel(key);
        Label val = new Label(value);
        val.setWrapText(true);
        val.setMinHeight(Region.USE_PREF_SIZE);
        if (key.equals("Command") || key.equals("Environment") || key.equals("Restart strategy")) {
            val.getStyleClass().add("mono");
        }
        GridPane.setValignment(k, javafx.geometry.VPos.TOP);
        config.addRow(row, k, val);
        return row + 1;
    }
}
