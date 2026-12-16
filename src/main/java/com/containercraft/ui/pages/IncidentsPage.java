package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.control.OrchestrationService;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventLog;
import com.containercraft.incident.IncidentManager;
import com.containercraft.incident.IncidentReplayEngine;
import com.containercraft.model.Incident;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.Format;
import com.containercraft.ui.components.EmptyState;
import com.containercraft.ui.components.EventTimeline;
import com.containercraft.ui.components.HBarChart;
import com.containercraft.ui.components.IncidentStrip;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;
import com.containercraft.ui.components.StatusPill;
import com.containercraft.ui.model.IncidentView;
import com.containercraft.ui.model.PolicyCharts;
import com.containercraft.ui.model.ReplayRows;
import com.containercraft.util.Durations;
import javafx.animation.PauseTransition;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Incidents (spec Module N, "Incident Timeline"): the failures of the data folder grouped into
 * incidents, a filterable list on the left; on the right the chosen incident's numbers, a time strip
 * (failures, restarts, recoveries), its events in order, and a replay under other restart strategies.
 *
 * <p>Incidents are recomputed from the event log (never stored, Phase 6), in the background: when the
 * page opens, after new events (debounced), and on Refresh. The replay runs the simulation in the
 * background too; its numbers are estimates and the page says so. "Get a recommendation" opens Policy
 * comparison for the incident.
 */
public final class IncidentsPage {

    private static final String ALL_WORKLOADS = "All workloads";
    private static final String ALL_STATUSES = "Any status";

    private final AppContext ctx;
    private final BiConsumer<String, String> recommend;        // (workload, incident id) -> Policy page
    private final StackPane root = new StackPane();
    private final SplitPane split = new SplitPane();
    private final ObservableList<Incident> rows = FXCollections.observableArrayList();
    private final TableView<Incident> table = new TableView<>(rows);
    private final ComboBox<String> workloadFilter = new ComboBox<>();
    private final ComboBox<String> statusFilter = new ComboBox<>();
    private final StackPane detailHolder = new StackPane();
    private final Node detailView;
    private VBox detailBox;
    private final TabPane tabs = new TabPane();
    private final Tab replayTab = new Tab("Replay");

    private final Label dTitle = new Label();
    private final StatusPill dKind = new StatusPill();
    private final StatusPill dStatus = new StatusPill();
    private final Label dCause = new Label();
    private final Label dStrategy = new Label();
    private final Label mFailures = new Label();
    private final Label mRestarts = new Label();
    private final Label mLoops = new Label();
    private final Label mDowntime = new Label();
    private final Label mRecovery = new Label();
    private final IncidentStrip strip = new IncidentStrip();
    private final ObservableList<DomainEvent> timelineEvents = FXCollections.observableArrayList();
    private final EventTimeline timeline = new EventTimeline(timelineEvents, 500);
    private final VBox replayBox = new VBox(14);
    private final Button recommendButton = new Button("Get a recommendation", new LucideIcon(Lucide.SLIDERS));

    private final Map<String, IncidentReplayEngine.Report> replays = new HashMap<>();
    private final PauseTransition reloadSoon = new PauseTransition(Duration.seconds(1.5));
    private List<Incident> all = List.of();
    private List<DomainEvent> events = List.of();
    private String selectedId;
    private boolean updating;
    private boolean loadedOnce;

    /** @param recommend opens Policy comparison for (workload, incident id) */
    public IncidentsPage(AppContext ctx, BiConsumer<String, String> recommend) {
        this.ctx = ctx;
        this.recommend = recommend;
        timeline.setOldestFirst(true);
        replayBox.getStyleClass().add("replay-box");          // Snapshots also saves it on its own
        detailView = detail();

        BorderPane list = new BorderPane(table);
        list.setTop(filters());
        BorderPane.setMargin(table, new Insets(12, 0, 0, 0));
        list.getStyleClass().addAll("panel", "compact-card");
        buildTable();
        detailHolder.getChildren().setAll(detailView);
        split.getItems().setAll(list, detailHolder);
        split.setDividerPositions(0.45);
        split.getStyleClass().add("workloads-split");
        SplitPane.setResizableWithParent(list, false);
        root.widthProperty().addListener((o, a, w) -> {
            Orientation want = w.doubleValue() < 900 ? Orientation.VERTICAL : Orientation.HORIZONTAL;
            if (split.getOrientation() != want) {
                split.setOrientation(want);
                split.setDividerPositions(want == Orientation.VERTICAL ? 0.34 : 0.45);
                detailBox.setPadding(want == Orientation.VERTICAL ? new Insets(16, 0, 0, 0) : new Insets(0, 0, 0, 16));
            }
        });
        root.getChildren().setAll(split);

        reloadSoon.setOnFinished(e -> reload());
        ctx.connection().events().addListener((ListChangeListener<DomainEvent>) c -> {
            // At most one reload per 1.5 s: a burst of events gives one reload, a steady stream one per period.
            if (root.getScene() != null && reloadSoon.getStatus() != javafx.animation.Animation.Status.RUNNING) {
                reloadSoon.playFromStart();
            }
        });
        root.sceneProperty().addListener((o, a, s) -> {
            if (s != null) {
                reload();
            }
        });
        reload();
    }

    public Node node() {
        return root;
    }

    // ------------------------------------------------------------------ layout

    private Node filters() {
        workloadFilter.getItems().setAll(ALL_WORKLOADS);
        workloadFilter.getSelectionModel().select(0);
        workloadFilter.setOnAction(e -> showList());
        workloadFilter.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(workloadFilter, Priority.ALWAYS);
        statusFilter.getItems().setAll(ALL_STATUSES, "Open", "Resolved", "Abandoned");
        statusFilter.getSelectionModel().select(0);
        statusFilter.setOnAction(e -> showList());
        Button refresh = new Button(null, new LucideIcon(Lucide.REFRESH_CW));
        refresh.getStyleClass().add(Styles.BUTTON_ICON);
        refresh.setTooltip(new Tooltip("Read the event log again (it also updates after new events)"));
        refresh.setOnAction(e -> reload());
        HBox bar = new HBox(8, workloadFilter, statusFilter, refresh);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private void buildTable() {
        TableColumn<Incident, String> id = new TableColumn<>("Incident");
        id.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().id()));
        TableColumn<Incident, String> wl = new TableColumn<>("Workload");
        wl.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().workload()));
        TableColumn<Incident, Incident> st = new TableColumn<>("Status");
        st.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        st.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Incident i, boolean empty) {
                super.updateItem(i, empty);
                if (empty || i == null) {
                    setGraphic(null);
                    return;
                }
                StatusPill p = new StatusPill();
                p.set(StatusPill.Kind.valueOf(IncidentView.level(i).name()), IncidentView.status(i.status()));
                setGraphic(p);
            }
        });
        TableColumn<Incident, String> started = new TableColumn<>("Started");
        started.setCellValueFactory(c -> new ReadOnlyStringWrapper(Format.time(c.getValue().start())));
        TableColumn<Incident, String> down = new TableColumn<>("Downtime");
        down.setCellValueFactory(c -> new ReadOnlyStringWrapper(Durations.format(c.getValue().downtime())));
        id.setMinWidth(70);
        wl.setMinWidth(64);
        st.setMinWidth(116);                                   // "Abandoned" pill
        started.setMinWidth(68);
        down.setMinWidth(66);
        table.getColumns().setAll(List.of(id, wl, st, started, down));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getStyleClass().add(Styles.STRIPED);
        Label empty = new Label("No incident matches the filter.");
        empty.getStyleClass().add(Styles.TEXT_MUTED);
        table.setPlaceholder(empty);
        table.getSelectionModel().selectedItemProperty().addListener((o, a, i) -> {
            if (!updating && i != null) {
                selectedId = i.id();
                fillDetail();
            }
        });
    }

    private Node detail() {
        dTitle.getStyleClass().add("detail-title");
        HBox title = new HBox(10, dTitle, dKind, dStatus);
        title.setAlignment(Pos.CENTER_LEFT);
        dCause.getStyleClass().add(Styles.TEXT_MUTED);
        dCause.setWrapText(true);
        dCause.setMinHeight(Region.USE_PREF_SIZE);
        dStrategy.getStyleClass().addAll("mono", Styles.TEXT_MUTED);
        // Five numbers in a row on a wide detail pane, 3 + 2 on a narrower one.
        Node metrics = new com.containercraft.ui.components.ResponsiveColumns(10, List.of(
                metric(mFailures, "Failures"), metric(mRestarts, "Restart attempts"), metric(mLoops, "Crash loops"),
                metric(mDowntime, "Downtime"), metric(mRecovery, "Recovered in")), List.of(
                new com.containercraft.ui.components.ResponsiveColumns.Breakpoint(620, 20, 20, 20, 20, 20),
                new com.containercraft.ui.components.ResponsiveColumns.Breakpoint(300, 33.3, 33.3, 33.4)));
        recommendButton.getStyleClass().add(Styles.ACCENT);
        recommendButton.setTooltip(new Tooltip("Compare restart strategies on this incident and get a recommendation"));
        recommendButton.setOnAction(e -> current().ifPresent(i -> recommend.accept(i.workload(), i.id())));
        dTitle.setMinWidth(Region.USE_PREF_SIZE);
        recommendButton.setMinWidth(Region.USE_PREF_SIZE);
        HBox action = new HBox(recommendButton);                // own row: never squeezed by the title
        VBox headCard = new VBox(10, title, dCause, dStrategy, metrics, action);
        headCard.getStyleClass().add("panel");
        headCard.setMinHeight(Region.USE_PREF_SIZE);

        VBox stripCard = DashboardPage.panel("Time strip", "From the first failure to the end (or now). Hover a marker.", strip);

        timeline.setMinHeight(200);
        ScrollPane replayScroll = new ScrollPane(replayBox);
        replayScroll.setFitToWidth(true);
        replayScroll.getStyleClass().add("page-scroll");
        tabs.getTabs().setAll(new Tab("Timeline", timeline), replayTab);
        replayTab.setContent(replayScroll);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getStyleClass().add("detail-tabs");
        VBox tabsCard = new VBox(tabs);
        tabsCard.getStyleClass().addAll("panel", "compact-card");
        VBox.setVgrow(tabs, Priority.ALWAYS);
        VBox.setVgrow(tabsCard, Priority.ALWAYS);
        tabsCard.setMinHeight(360);                            // room for the timeline; the pane scrolls

        VBox box = new VBox(14, headCard, stripCard, tabsCard);
        box.setPadding(new Insets(0, 0, 0, 16));
        detailBox = box;
        ScrollPane scroll = new ScrollPane(box);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.getStyleClass().add("detail-scroll");          // not page-scroll: keeps the 16 px gap
        return scroll;
    }

    private static Node metric(Label value, String name) {
        return Metric.of(value, name);
    }

    // ------------------------------------------------------------------ data

    /** Reads the event log and recomputes the incidents, off the FX thread. */
    private void reload() {
        OrchestrationService s = ctx.connection().openService();
        if (s == null) {
            return;
        }
        ctx.jobs().quiet(p -> {
            List<DomainEvent> ev = s.events().stream().map(EventLog.Stored::event).toList();
            return new Loaded(ev, IncidentManager.withDefaults().incidents(ev, s.now()));
        }, loaded -> {
            if (ctx.connection().openService() != s) {
                return;                                        // the folder changed meanwhile
            }
            events = loaded.events();
            all = loaded.incidents();
            loadedOnce = true;
            List<String> names = new ArrayList<>();
            names.add(ALL_WORKLOADS);
            all.stream().map(Incident::workload).distinct().sorted().forEach(names::add);
            String keep = workloadFilter.getValue();
            if (!workloadFilter.getItems().equals(names)) {
                workloadFilter.getItems().setAll(names);
                workloadFilter.getSelectionModel().select(names.contains(keep) ? keep : ALL_WORKLOADS);
            }
            showList();
        }, err -> ctx.toasts().error("Could not read the incidents: " + err.getMessage()));
    }

    private record Loaded(List<DomainEvent> events, List<Incident> incidents) {
    }

    private void showList() {
        if (loadedOnce && all.isEmpty()) {
            Button refresh = new Button("Check again", new LucideIcon(Lucide.REFRESH_CW));
            refresh.setOnAction(e -> reload());
            root.getChildren().setAll(new EmptyState(Lucide.CHECK_CIRCLE, "No incidents yet",
                    "An incident starts when an instance fails: a crash, a failed health check or a chaos kill. "
                            + "Deploy the \"flaky\" example to see one.", List.of("Timeline", "Replay", "Recommendation"), refresh));
            return;
        }
        if (root.getChildren().isEmpty() || root.getChildren().get(0) != split) {
            root.getChildren().setAll(split);
        }
        String wl = ALL_WORKLOADS.equals(workloadFilter.getValue()) ? null : workloadFilter.getValue();
        Incident.Status st = switch (statusFilter.getValue() == null ? ALL_STATUSES : statusFilter.getValue()) {
            case "Open" -> Incident.Status.OPEN;
            case "Resolved" -> Incident.Status.RESOLVED;
            case "Abandoned" -> Incident.Status.ABANDONED;
            default -> null;
        };
        List<Incident> visible = IncidentView.filter(all, wl, st);
        updating = true;
        try {
            rows.setAll(visible);
            if ((selectedId == null || visible.stream().noneMatch(i -> i.id().equals(selectedId))) && !visible.isEmpty()) {
                selectedId = visible.get(0).id();
            }
            visible.stream().filter(i -> i.id().equals(selectedId)).findFirst()
                    .ifPresentOrElse(i -> table.getSelectionModel().select(i), () -> table.getSelectionModel().clearSelection());
        } finally {
            updating = false;
        }
        fillDetail();
    }

    private java.util.Optional<Incident> current() {
        return all.stream().filter(i -> i.id().equals(selectedId)).findFirst();
    }

    private void fillDetail() {
        java.util.Optional<Incident> sel = current();
        if (sel.isEmpty()) {
            detailHolder.getChildren().setAll(new EmptyState(Lucide.ALERT_TRIANGLE, "Choose an incident",
                    "Pick one in the list to see its timeline and replay it.", List.of()));
            return;
        }
        detailHolder.getChildren().setAll(detailView);
        Incident i = sel.get();
        dTitle.setText(i.id() + " · " + i.workload());
        dKind.set(i.kind() == Incident.Kind.CRASH_LOOP ? StatusPill.Kind.BAD
                : i.kind() == Incident.Kind.REPEATED_FAILURE ? StatusPill.Kind.WARN : StatusPill.Kind.IDLE, IncidentView.kind(i.kind()));
        dStatus.set(StatusPill.Kind.valueOf(IncidentView.level(i).name()), IncidentView.status(i.status()));
        dCause.setText("Cause: " + i.cause() + (i.causeDetail() == null || i.causeDetail().isBlank() ? "" : " - " + i.causeDetail())
                + ". Instances: " + String.join(", ", new java.util.TreeSet<>(i.instances()))
                + (i.endReason() == null || i.endReason().isBlank() ? "" : ". Ended: " + i.endReason()) + ".");
        dStrategy.setText("Strategy at the time: " + i.strategy());
        mFailures.setText(Integer.toString(i.failures()));
        mRestarts.setText(Integer.toString(i.restartAttempts()));
        mLoops.setText(Integer.toString(i.crashLoopEntries()));
        mDowntime.setText(Durations.format(i.downtime()));
        mRecovery.setText(IncidentView.recovery(i));
        recommendButton.setText("Compare strategies for " + i.workload());

        List<DomainEvent> tl = IncidentView.timeline(i, events);
        timelineEvents.setAll(tl);
        strip.show(i.start(), i.end().orElse(i.observedUntil()), i.status() == Incident.Status.OPEN, IncidentView.markers(i, tl));
        showReplay(i);
    }

    // ------------------------------------------------------------------ replay

    private void showReplay(Incident i) {
        replayBox.getChildren().clear();
        replayBox.setPadding(new Insets(6, 4, 8, 4));
        IncidentReplayEngine.Report report = replays.get(i.id());
        Button run = new Button(report == null ? "Replay this incident" : "Replay again", new LucideIcon(Lucide.PLAY));
        run.setMinWidth(Region.USE_PREF_SIZE);
        if (report == null) {
            run.getStyleClass().add(Styles.ACCENT);
        }
        run.setOnAction(e -> replay(i));
        Label note = new Label("Runs the incident again in the simulation under the recorded strategy and "
                + IncidentReplayEngine.DEFAULT_ALTERNATIVES.size() + " others. Simulated: the timings are estimates "
                + "from the recorded events. Nothing real is restarted.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(note, Priority.ALWAYS);
        HBox top = new HBox(12, run, note);
        top.setAlignment(Pos.CENTER_LEFT);
        replayBox.getChildren().add(top);
        if (report == null) {
            return;
        }
        List<ReplayRows.Row> rowsData = ReplayRows.of(report);
        replayBox.getChildren().add(replayTable(rowsData));

        String best = ReplayRows.lowestDowntime(rowsData).map(ReplayRows.Row::strategy).orElse(null);
        List<PolicyCharts.Bar> bars = new ArrayList<>();
        for (ReplayRows.Row r : rowsData) {
            if (!r.recorded()) {
                bars.add(new PolicyCharts.Bar(r.strategy(), r.downtimeMillis(), r.downtime(), true,
                        r.strategy().equals(best), r.strategy().equals(i.strategy())));
            }
        }
        HBarChart chart = new HBarChart();
        chart.setBars(bars);
        Label ct = new Label("Downtime in the replay (lower is better)");
        ct.getStyleClass().add("card-title");
        replayBox.getChildren().addAll(ct, chart);

        Label model = new Label("Failure model: " + report.model().describe());
        model.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        model.setWrapText(true);
        model.setMinHeight(Region.USE_PREF_SIZE);
        VBox fidelity = new VBox(2);
        for (String f : report.fidelity()) {
            Label l = new Label(f);
            l.getStyleClass().addAll(Styles.TEXT_MUTED, "mono");         // the lines are aligned with spaces
            l.setWrapText(true);
            l.setMinHeight(Region.USE_PREF_SIZE);
            fidelity.getChildren().add(l);
        }
        Label ft = new Label("How close is the replay to the recording?");
        ft.getStyleClass().add("text-bold");
        replayBox.getChildren().addAll(ft, fidelity, model);
    }

    /** One compact row per run: the strategy, what kind of run it is, and its numbers as chips (they wrap). */
    private static Node replayTable(List<ReplayRows.Row> data) {
        VBox list = new VBox(8);
        for (ReplayRows.Row r : data) {
            Label kind = new Label(r.kind());
            kind.getStyleClass().addAll("replay-kind", r.recorded() ? "replay-recorded" : "replay-sim");
            kind.setMinWidth(Region.USE_PREF_SIZE);
            Label name = new Label(r.strategy());
            name.getStyleClass().addAll("mono", "replay-strategy");
            name.setWrapText(true);
            name.setMinHeight(Region.USE_PREF_SIZE);
            HBox head = new HBox(10, kind, name);
            head.setAlignment(Pos.CENTER_LEFT);
            javafx.scene.layout.FlowPane chips = new javafx.scene.layout.FlowPane(6, 6,
                    chip(r.status()), chip(count(r.failures(), "failure")), chip(count(r.restarts(), "restart")),
                    chip(r.wasted().equals("-") ? "wasted: not measured" : r.wasted() + " wasted"),
                    chip(count(r.crashLoops(), "crash loop")), chip("downtime " + r.downtime()),
                    chip(switch (r.recovery()) {
                        case "ongoing" -> "not recovered yet";
                        case "-" -> "not recovered";
                        default -> "recovered in " + r.recovery();
                    }));
            VBox row = new VBox(8, head, chips);
            row.getStyleClass().add("replay-row");
            row.setMinHeight(Region.USE_PREF_SIZE);
            list.getChildren().add(row);
        }
        Label legend = new Label("Wasted: restarts that failed again within the stability window. Downtime: time with "
                + "fewer ready instances than desired. \"-\": not applicable (not recovered, or not measured).");
        legend.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        legend.setWrapText(true);
        legend.setMinHeight(Region.USE_PREF_SIZE);
        list.getChildren().add(legend);
        return list;
    }

    private static String count(int n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }

    private static Label chip(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("replay-chip");
        return l;
    }

    /** Replays the incident in the background; the report is kept for this incident. */
    public void replay(Incident i) {
        List<DomainEvent> ev = events;
        ctx.jobs().run("Replaying " + i.id() + " under " + (IncidentReplayEngine.DEFAULT_ALTERNATIVES.size() + 1)
                        + " strategies...",
                p -> new IncidentReplayEngine(IncidentManager.withDefaults(), 42)
                        .compare(i, IncidentManager.resources(ev, i.workload()), IncidentReplayEngine.DEFAULT_ALTERNATIVES, null),
                report -> {
                    replays.put(i.id(), report);
                    if (i.id().equals(selectedId)) {
                        showReplay(i);
                    }
                    ctx.toasts().success("Replayed " + i.id() + " under " + report.results().size() + " strategies.");
                },
                err -> ctx.toasts().error("Replay of " + i.id() + " failed: " + err.getMessage()));
    }

    /** The workload of the selected incident, if one is selected. */
    public java.util.Optional<String> selectedWorkload() {
        return current().map(Incident::workload);
    }

    /** For snapshots: replays the selected incident (if any). */
    public void replaySelected() {
        tabs.getSelectionModel().select(replayTab);
        current().ifPresent(this::replay);
    }

    /** Selects an incident in the list (e.g. from elsewhere). */
    public void select(String incidentId) {
        selectedId = incidentId;
        showList();
    }
}
