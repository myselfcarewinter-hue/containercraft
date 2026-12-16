package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.chaos.ChaosInjection;
import com.containercraft.chaos.ChaosScenario;
import com.containercraft.control.OrchestrationService;
import com.containercraft.control.WorkloadView;
import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.PolicyEvaluator;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import com.containercraft.simulation.SimulationSetup;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.Dialogs;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;
import com.containercraft.ui.components.NodeCard;
import com.containercraft.ui.components.ResponsiveColumns;
import com.containercraft.ui.model.ChaosForm;
import com.containercraft.ui.model.PolicyForm;
import com.containercraft.ui.model.SimRuns;
import com.containercraft.util.Durations;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Chaos Lab (spec Module N, "Chaos Testing"; Module G): build a simulated test bed, pick failure
 * scenarios and run the experiment, with one restart strategy (what happened, per workload and node)
 * or with several (a saved comparison report with charts and a recommendation). All of it runs in the
 * simulation, in the background, and touches no real process. The one real action is a separate
 * card: crash one instance this app launched, after a confirmation (the shell's {@code chaos-crash}).
 */
public final class ChaosLabPage {

    private final AppContext ctx;
    private final ScrollPane root;

    private final Spinner<Integer> workloads = new Spinner<>(1, 8, 3);
    private final Spinner<Integer> instances = new Spinner<>(1, 4, 2);
    private final Spinner<Integer> nodes = new Spinner<>(1, 8, 4);
    private final ComboBox<String> scheduler = new ComboBox<>(FXCollections.observableArrayList(
            "least-loaded", "round-robin", "bin-packing"));
    private final ComboBox<String> background = new ComboBox<>(FXCollections.observableArrayList(
            "none", "random:mttf=5m", "random:mttf=2m"));
    private final ComboBox<String> duration = new ComboBox<>(FXCollections.observableArrayList("2m", "5m", "10m", "30m"));
    private final Spinner<Integer> seed = new Spinner<>(1, 999_999, 42);

    private final ComboBox<ChaosForm.ScenarioType> type = new ComboBox<>(FXCollections.observableArrayList(
            ChaosForm.ScenarioType.values()));
    private final ComboBox<String> target = new ComboBox<>();
    private final TextField scenarioText = new TextField();
    private final Label scenarioHelp = new Label();
    private final Label scenarioError = new Label();
    private final VBox scenarioList = new VBox(8);
    private final List<String> scenarios = new ArrayList<>();

    private final ComboBox<String> strategy = new ComboBox<>();
    private final List<CheckBox> compareBoxes = new ArrayList<>();
    private final Spinner<Integer> runs = new Spinner<>(1, 10, 3);
    private final Button runButton = new Button("Run experiment", new LucideIcon(Lucide.PLAY));
    private final Button compareButton = new Button("Compare strategies", new LucideIcon(Lucide.SLIDERS));
    private final Label runError = new Label();
    private final VBox results = new VBox(16);

    private final ComboBox<String> realInstance = new ComboBox<>();

    public ChaosLabPage(AppContext ctx) {
        this.ctx = ctx;
        Node top = new ResponsiveColumns(16, List.of(testBed(), scenarioCard()),
                List.of(new ResponsiveColumns.Breakpoint(900, 42, 58)));
        results.setMinHeight(Region.USE_PREF_SIZE);
        VBox column = new VBox(16, top, runCard(), results, realCard());
        column.setMinHeight(Region.USE_PREF_SIZE);
        root = new ScrollPane(column);
        root.setFitToWidth(true);
        root.getStyleClass().add("page-scroll");
        addScenario(ChaosForm.ScenarioType.REPEATED_FAILURE.example("svc-1", "svc-1-1", "node-1"));
        ctx.live().snapshot().addListener((o, a, s) -> updateRealInstances(s.workloads()));
        updateRealInstances(ctx.live().current().workloads());
    }

    public Node node() {
        return root;
    }

    // ------------------------------------------------------------------ test bed

    private Node testBed() {
        for (Spinner<Integer> s : List.of(workloads, instances, nodes, seed)) {
            s.setEditable(true);
            s.setMaxWidth(Double.MAX_VALUE);
        }
        scheduler.getSelectionModel().select(0);
        background.setEditable(true);
        background.getSelectionModel().select(0);
        background.setTooltip(new Tooltip("Failures besides the chaos: none, or random crashes with a mean time to failure"));
        duration.setEditable(true);
        duration.getSelectionModel().select(1);
        for (ComboBox<?> c : List.of(scheduler, background, duration)) {
            c.setMaxWidth(Double.MAX_VALUE);
        }
        workloads.valueProperty().addListener((o, a, b) -> updateTargets());
        instances.valueProperty().addListener((o, a, b) -> updateTargets());

        GridPane g = grid();
        g.addRow(0, ReportView.key("Workloads"), workloads, ReportView.key("Instances"), instances);
        g.addRow(1, ReportView.key("Nodes"), nodes, ReportView.key("Seed"), seed);
        g.add(ReportView.key("Scheduler"), 0, 2);
        g.add(scheduler, 1, 2, 3, 1);                          // long values get the full width
        g.add(ReportView.key("Background"), 0, 3);
        g.add(background, 1, 3, 3, 1);
        g.addRow(4, ReportView.key("Duration"), duration);
        Label note = new Label("Simulated workloads svc-1..svc-N on simulated nodes, in virtual time: minutes run in "
                + "seconds, the same seed gives the same result, and no real process is touched.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        return DashboardPage.panel("Test bed", "What the experiment runs on.", new VBox(12, g, note));
    }

    private static GridPane grid() {
        return FormGrid.of();
    }

    /** The setup in the form, or an explanation of what is wrong. */
    private SimulationSetup setup() {
        return new SimulationSetup(seed.getValue(), nodes.getValue(), 0, 0, scheduler.getValue(), workloads.getValue(),
                instances.getValue(), FormGrid.text(background), Duration.ofSeconds(2));
    }

    private Duration durationValue() {
        Duration d = Durations.parse(FormGrid.text(duration));
        if (d.isZero() || d.isNegative() || d.compareTo(Duration.ofHours(2)) > 0) {
            throw new IllegalArgumentException("duration must be between 1s and 2h");
        }
        return d;
    }

    // ------------------------------------------------------------------ scenarios

    private Node scenarioCard() {
        type.getSelectionModel().select(ChaosForm.ScenarioType.CRASH);
        type.setOnAction(e -> fillExample());
        target.setOnAction(e -> fillExample());
        updateTargets();
        scenarioText.getStyleClass().add("mono");
        scenarioText.textProperty().addListener((o, a, b) -> {
            Optional<String> err = b.isBlank() ? Optional.empty() : ChaosForm.check(b);
            scenarioError.setText(err.orElse(""));
            scenarioError.setVisible(err.isPresent());
            scenarioError.setManaged(err.isPresent());
            scenarioText.pseudoClassStateChanged(Styles.STATE_DANGER, err.isPresent());
        });
        scenarioHelp.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        scenarioHelp.setWrapText(true);
        scenarioHelp.setMinHeight(Region.USE_PREF_SIZE);
        scenarioError.getStyleClass().add("field-error");
        scenarioError.setWrapText(true);
        scenarioError.setVisible(false);
        scenarioError.setManaged(false);
        Button add = new Button("Add", new LucideIcon(Lucide.PLUS));
        add.setMinWidth(Region.USE_PREF_SIZE);
        add.setOnAction(e -> {
            String t = scenarioText.getText().trim();
            if (ChaosForm.check(t).isEmpty() && !t.isEmpty()) {
                addScenario(t);
            }
        });
        type.setMaxWidth(Double.MAX_VALUE);
        target.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(type, Priority.ALWAYS);
        HBox.setHgrow(target, Priority.ALWAYS);
        HBox pick = new HBox(10, type, target);
        HBox.setHgrow(scenarioText, Priority.ALWAYS);
        HBox edit = new HBox(10, scenarioText, add);
        fillExample();
        Label listTitle = new Label("In this experiment");
        listTitle.getStyleClass().add("text-bold");
        return DashboardPage.panel("Chaos scenarios", "Pick a failure and a target, adjust the numbers, then Add.",
                new VBox(10, pick, scenarioHelp, edit, scenarioError, listTitle, scenarioList));
    }

    private void updateTargets() {
        String keep = target.getValue();
        List<String> t = ChaosForm.targets(workloads.getValue(), instances.getValue());
        target.getItems().setAll(t);
        target.setValue(keep != null && t.contains(keep) ? keep : t.get(0));
    }

    private void fillExample() {
        ChaosForm.ScenarioType t = type.getValue();
        String tg = target.getValue() == null ? "svc-1" : target.getValue();
        boolean nodeType = t == ChaosForm.ScenarioType.NODE_OVERLOAD;
        target.setDisable(nodeType);
        scenarioText.setText(t.example(ChaosForm.workloadOf(tg), ChaosForm.instanceOf(tg), "node-1"));
        scenarioHelp.setText(t.description() + (nodeType ? " Targets a node (node-1..node-N)." : ""));
    }

    private void addScenario(String text) {
        scenarios.add(text);
        Label l = new Label(text);
        l.getStyleClass().add("mono");
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(l, Priority.ALWAYS);
        l.setMaxWidth(Double.MAX_VALUE);
        Button remove = new Button(null, new LucideIcon(Lucide.X, 14));
        remove.getStyleClass().addAll(Styles.BUTTON_ICON, Styles.FLAT);
        remove.setTooltip(new Tooltip("Remove this scenario"));
        HBox row = new HBox(8, l, remove);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("replay-row");
        remove.setOnAction(e -> {
            scenarios.remove(text);
            scenarioList.getChildren().remove(row);
            showEmptyScenarios();
        });
        scenarioList.getChildren().removeIf(n -> n instanceof Label);
        scenarioList.getChildren().add(row);
    }

    private void showEmptyScenarios() {
        if (scenarios.isEmpty()) {
            Label none = new Label("No scenario: the run is a baseline with background failures only.");
            none.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
            scenarioList.getChildren().setAll(none);
        }
    }

    // ------------------------------------------------------------------ run

    private Node runCard() {
        strategy.getItems().setAll(PolicyForm.OFFERED);
        strategy.setEditable(true);
        strategy.setValue("backoff:initial=1s,max=30s,attempts=5");
        strategy.setMaxWidth(Double.MAX_VALUE);
        strategy.getEditor().getStyleClass().add("mono");
        HBox.setHgrow(strategy, Priority.ALWAYS);
        runButton.getStyleClass().add(Styles.ACCENT);
        runButton.setMinWidth(Region.USE_PREF_SIZE);
        runButton.setOnAction(e -> runOne());
        HBox one = new HBox(10, ReportView.key("Strategy"), strategy, runButton);
        one.setAlignment(Pos.CENTER_LEFT);

        FlowPane boxes = new FlowPane(16, 8);
        for (String s : PolicyForm.OFFERED) {
            CheckBox c = new CheckBox(s);
            c.getStyleClass().add("mono");
            c.setSelected(true);
            compareBoxes.add(c);
            boxes.getChildren().add(c);
        }
        runs.setEditable(true);
        runs.setPrefWidth(90);
        compareButton.setMinWidth(Region.USE_PREF_SIZE);
        compareButton.setOnAction(e -> runCompare());
        HBox many = new HBox(10, ReportView.key("Runs per strategy"), runs, compareButton);
        many.setAlignment(Pos.CENTER_LEFT);

        runError.getStyleClass().add("field-error");
        runError.setWrapText(true);
        runError.setVisible(false);
        runError.setManaged(false);
        Label note = new Label("Run experiment shows what happened under one strategy. Compare strategies runs each "
                + "ticked strategy on the same seeds, saves a report in the data folder and recommends one for a goal. "
                + "Cancel a long run with Cancel in the status bar.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        return DashboardPage.panel("Run", "One strategy in detail, or several side by side.",
                new VBox(12, one, new VBox(8, ReportView.key("Compare these"), boxes), many, runError, note));
    }

    private void showRunError(String message) {
        runError.setText(message);
        runError.setVisible(message != null);
        runError.setManaged(message != null);
    }

    /** Runs the experiment with one strategy (the Run button; also used for snapshots). */
    public void runOne() {
        SimulationSetup s;
        Duration d;
        String st = FormGrid.text(strategy);
        try {
            s = setup();
            d = durationValue();
            com.containercraft.recovery.StrategyFactory.validate(st);
        } catch (IllegalArgumentException e) {
            showRunError(e.getMessage());
            return;
        }
        showRunError(null);
        List<String> sc = List.copyOf(scenarios);
        long chaosSeed = seed.getValue();
        setRunning(true);
        ctx.jobs().run("Chaos experiment (" + Durations.format(d) + " virtual, " + st + ")...",
                p -> SimRuns.chaos(s, st, d, sc, chaosSeed, f -> p.update("Simulating... " + Math.round(f * 100) + "%", f),
                        p::cancelled),
                r -> {
                    setRunning(false);
                    showOne(r, d);
                    ctx.toasts().success("Experiment done: " + r.injectedCrashes() + " injected crash(es).");
                },
                err -> {
                    setRunning(false);
                    if (!(err instanceof java.util.concurrent.CancellationException)) {
                        showRunError(err.getMessage());
                    }
                });
    }

    private void runCompare() {
        List<String> chosen = compareBoxes.stream().filter(CheckBox::isSelected).map(CheckBox::getText).toList();
        SimulationSetup s;
        Duration d;
        try {
            if (chosen.size() < 2) {
                throw new IllegalArgumentException("Tick at least two strategies to compare.");
            }
            s = setup();
            d = durationValue();
        } catch (IllegalArgumentException e) {
            showRunError(e.getMessage());
            return;
        }
        showRunError(null);
        OrchestrationService svc = ctx.connection().openService();
        Path dir = svc == null ? Path.of("reports") : svc.store().dataDir().resolve("reports");
        List<String> sc = List.copyOf(scenarios);
        int n = runs.getValue();
        setRunning(true);
        ctx.jobs().run("Comparing " + chosen.size() + " strategies x " + n + " run(s)...", p -> {
            ChaosScenario scenario = new ChaosScenario(s, d, sc, s.seed());
            String id = ComparisonReport.freeId(dir, "lab-chaos-seed" + s.seed() + "-" + n + "runs");
            ComparisonReport report = new PolicyEvaluator().evaluate(scenario, chosen, n, s.seed(), id, Instant.now());
            List<Path> files = report.write(dir);
            return new Saved(report, files.get(0));
        }, saved -> {
            setRunning(false);
            results.getChildren().setAll(ReportView.comparison(ctx, saved.report(), saved.file()));
            ctx.toasts().success("Comparison saved as " + saved.file().getFileName() + ".");
        }, err -> {
            setRunning(false);
            showRunError(err.getMessage());
        });
    }

    private record Saved(ComparisonReport report, Path file) {
    }

    private void setRunning(boolean running) {
        runButton.setDisable(running);
        compareButton.setDisable(running);
    }

    private void showOne(SimRuns.ChaosRun r, Duration d) {
        Duration down = r.workloads().stream().map(WorkloadMetrics::downtime).reduce(Duration.ZERO, Duration::plus);
        int restarts = r.workloads().stream().mapToInt(WorkloadMetrics::restarts).sum();
        int loops = r.workloads().stream().mapToInt(WorkloadMetrics::crashLoopEntries).sum();
        Node numbers = Metric.row(List.of(
                Metric.of(Long.toString(r.injectedCrashes()), "Injected crashes"),
                Metric.of(Integer.toString(r.injections().size()), "Injections"),
                Metric.of(Durations.format(down), "Downtime, all workloads"),
                Metric.of(Integer.toString(restarts), "Automatic restarts"),
                Metric.of(Integer.toString(loops), "Crash loops")));

        VBox inj = new VBox(4);
        for (ChaosInjection i : r.injections().stream().limit(200).toList()) {
            Label t = new Label(clock(i.at()));
            t.getStyleClass().addAll("mono", Styles.TEXT_MUTED);
            t.setMinWidth(Region.USE_PREF_SIZE);
            Label sc = new Label(i.scenario());
            sc.getStyleClass().add("replay-chip");
            sc.setMinWidth(Region.USE_PREF_SIZE);
            Label tg = new Label(i.target());
            tg.getStyleClass().add("mono");
            tg.setMinWidth(Region.USE_PREF_SIZE);
            Label det = new Label(i.detail());
            det.getStyleClass().add(Styles.TEXT_MUTED);
            HBox row = new HBox(10, t, sc, tg, det);
            row.setAlignment(Pos.CENTER_LEFT);
            inj.getChildren().add(row);
        }
        if (r.injections().isEmpty()) {
            inj.getChildren().add(new Label("Nothing was injected (no scenario, or no target was running at the time)."));
        } else if (r.injections().size() > 200) {
            inj.getChildren().add(new Label("... " + (r.injections().size() - 200) + " more"));
        }

        Node table = ReportView.table(r.workloads(), List.of(
                ReportView.col("Workload", WorkloadMetrics::workload, 80, true),
                ReportView.col("Downtime", m -> Durations.format(m.downtime()), 76, false),
                ReportView.col("Availability", m -> String.format(Locale.ROOT, "%.1f%%", m.availability() * 100), 90, false),
                ReportView.col("Failures", m -> Integer.toString(m.failures()), 66, false),
                ReportView.col("Restarts", m -> Integer.toString(m.restarts()), 66, false),
                ReportView.col("Wasted", m -> Integer.toString(m.wastedRestarts()), 60, false),
                ReportView.col("Loops", m -> Integer.toString(m.crashLoopEntries()), 54, false),
                ReportView.col("MTTR", m -> m.mttr().map(Durations::format).orElse("-"), 64, false),
                ReportView.col("Success", m -> m.recoverySuccessRate()
                        .map(v -> String.format(Locale.ROOT, "%.0f%%", v * 100)).orElse("-"), 66, false)));

        List<Node> cards = r.cluster().nodes().stream().map(n -> (Node) new NodeCard(n)).toList();
        Node nodeGrid = new ResponsiveColumns(16, cards, List.of(new ResponsiveColumns.Breakpoint(900, 50, 50)));

        results.getChildren().setAll(
                DashboardPage.panel("Result: " + r.strategy(), Durations.format(d) + " of virtual time. Simulated: "
                        + "numbers are estimates from the model, not measurements.", numbers),
                DashboardPage.panel("Injections", "Time since the start, scenario, target, what happened.", inj),
                DashboardPage.panel("Workloads", "\"-\" = not applicable (nothing recovered or decided).", table),
                nodeGrid);
    }

    /** Virtual time since start as {@code +MM:SS.mmm} (hours shown when needed). */
    static String clock(Duration d) {
        long ms = d.toMillis();
        return ms >= 3_600_000
                ? String.format(Locale.ROOT, "+%d:%02d:%02d", ms / 3_600_000, (ms / 60_000) % 60, (ms / 1000) % 60)
                : String.format(Locale.ROOT, "+%02d:%02d.%03d", ms / 60_000, (ms / 1000) % 60, ms % 1000);
    }

    // ------------------------------------------------------------------ real processes

    private Node realCard() {
        realInstance.setPromptText("A running instance");
        // JavaFX hides the prompt once the value was set back to null (here: the list refreshes while
        // the crashed instance restarts), leaving an empty box. Show the prompt ourselves.
        realInstance.setButtonCell(new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                boolean none = empty || item == null;
                setText(none ? realInstance.getPromptText() : item);
                getStyleClass().remove(Styles.TEXT_MUTED);
                if (none) {
                    getStyleClass().add(Styles.TEXT_MUTED);
                }
            }
        });
        realInstance.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(realInstance, Priority.ALWAYS);
        Button crash = new Button("Crash this instance", new LucideIcon(Lucide.ZAP));
        crash.getStyleClass().add(Styles.DANGER);
        crash.setMinWidth(Region.USE_PREF_SIZE);
        crash.disableProperty().bind(realInstance.valueProperty().isNull());
        crash.setOnAction(e -> crashReal());
        HBox row = new HBox(10, realInstance, crash);
        row.setAlignment(Pos.CENTER_LEFT);
        Label note = new Label("This ends a real process: only instances Container Craft launched are listed. Its "
                + "restart strategy then decides what happens, like after a real crash. You are asked to confirm.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        VBox p = DashboardPage.panel("Real processes", "Test a real workload's recovery by crashing one instance.",
                new VBox(10, row, note));
        p.getStyleClass().add("danger-zone");
        return p;
    }

    private void updateRealInstances(List<WorkloadView> views) {
        List<String> ids = views.stream().flatMap(v -> v.instances().stream())
                .filter(i -> i.state() == LifecycleState.RUNNING || i.state() == LifecycleState.UNHEALTHY)
                .map(InstanceView::instanceId).sorted().toList();
        if (!realInstance.getItems().equals(ids)) {
            String keep = realInstance.getValue();
            realInstance.getItems().setAll(ids);
            realInstance.setValue(keep != null && ids.contains(keep) ? keep : null);
        }
    }

    private void crashReal() {
        String id = realInstance.getValue();
        if (id == null || !Dialogs.confirm(ctx.stage(), "Crash a real process", "Crash " + id + "?",
                "This ends the real operating-system process of " + id + ". Its restart strategy decides whether it "
                        + "is started again. Use it to test recovery.", "Crash " + id, true)) {
            return;
        }
        OrchestrationService s = ctx.connection().openService();
        ctx.jobs().run("Crashing " + id + "...", p -> s.chaosCrash(id, true), msg -> {
            ctx.toasts().info(msg);
            ctx.live().refreshNow();
        }, err -> ctx.toasts().error("Could not crash " + id + ": " + err.getMessage()));
    }
}
