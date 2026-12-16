package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.control.OrchestrationService;
import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.SchedulingReport;
import com.containercraft.simulation.SimulationSetup;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.LiveData;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;
import com.containercraft.ui.components.NodeCard;
import com.containercraft.ui.components.ResponsiveColumns;
import com.containercraft.ui.model.SimRuns;
import com.containercraft.util.Durations;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Nodes (spec Module N, "Node Monitoring"): real mode has one logical node, this computer (decision 3),
 * shown with the CPU and memory its workloads declared (not measured, not enforced). Simulated worker
 * nodes are shown by running the simulated test bed in the background: each node's CPU and memory
 * meters, load over the run and the instances placed on it. A scheduler comparison places the same
 * requests with each scheduler and can be saved as a report. Everything simulated says so.
 */
public final class NodesPage {

    private final AppContext ctx;
    private final ScrollPane root;

    private final Label localInstances = new Label("-");
    private final Label localWorkloads = new Label("-");
    private final Label localCpu = new Label("-");
    private final Label localMemory = new Label("-");

    private final Spinner<Integer> nodes = new Spinner<>(1, 8, 4);
    private final ComboBox<String> scheduler = new ComboBox<>(FXCollections.observableArrayList(
            "least-loaded", "round-robin", "bin-packing"));
    private final Spinner<Integer> workloads = new Spinner<>(1, 12, 4);
    private final Spinner<Integer> instances = new Spinner<>(1, 4, 2);
    private final ComboBox<String> background = new ComboBox<>(FXCollections.observableArrayList(
            "none", "random:mttf=5m", "random:mttf=2m"));
    private final ComboBox<String> duration = new ComboBox<>(FXCollections.observableArrayList("2m", "5m", "10m"));
    private final Spinner<Integer> seed = new Spinner<>(1, 999_999, 42);
    private final Button simulate = new Button("Run simulation", new LucideIcon(Lucide.PLAY));
    private final VBox clusterResult = new VBox(16);

    private final Spinner<Integer> schedNodes = new Spinner<>(1, 8, 4);
    private final Spinner<Integer> requests = new Spinner<>(1, 200, 12);
    private final Spinner<Integer> schedSeed = new Spinner<>(1, 999_999, 42);
    private final Spinner<Integer> schedRuns = new Spinner<>(1, 20, 5);
    private final Button compare = new Button("Compare schedulers", new LucideIcon(Lucide.SLIDERS));
    private final VBox schedResult = new VBox(16);
    private final Label error = new Label();

    public NodesPage(AppContext ctx) {
        this.ctx = ctx;
        clusterResult.setMinHeight(Region.USE_PREF_SIZE);
        schedResult.setMinHeight(Region.USE_PREF_SIZE);
        error.getStyleClass().add("field-error");
        error.setWrapText(true);
        error.setVisible(false);
        error.setManaged(false);
        VBox column = new VBox(16, localCard(), clusterCard(), clusterResult, schedulerCard(), schedResult);
        column.setMinHeight(Region.USE_PREF_SIZE);
        root = new ScrollPane(column);
        root.setFitToWidth(true);
        root.getStyleClass().add("page-scroll");
        ctx.live().snapshot().addListener((o, a, s) -> showLocal(s));
        showLocal(ctx.live().current());
    }

    public Node node() {
        return root;
    }

    // ------------------------------------------------------------------ this computer

    private Node localCard() {
        Label note = new Label("Real workloads run on one logical node: this computer. The sizes are what the "
                + "workloads declared when they were deployed; Container Craft does not measure or enforce CPU or "
                + "memory, and processes are not isolated.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        return DashboardPage.panel("This computer (local)", "The real node.", new VBox(12, Metric.row(List.of(
                Metric.of(localInstances, "Instances running"), Metric.of(localWorkloads, "Workloads"),
                Metric.of(localCpu, "Declared CPU"), Metric.of(localMemory, "Declared memory"))), note));
    }

    private void showLocal(LiveData.Snapshot s) {
        SimRuns.LocalNode n = SimRuns.local(s.workloads());
        localInstances.setText(Integer.toString(n.runningInstances()));
        localWorkloads.setText(Integer.toString(n.workloads()));
        localCpu.setText(n.declaredCpu() + "m");
        localMemory.setText(n.declaredMemory() + " MB");
    }

    // ------------------------------------------------------------------ simulated cluster

    private Node clusterCard() {
        for (Spinner<Integer> s : List.of(nodes, workloads, instances, seed, schedNodes, requests, schedSeed, schedRuns)) {
            s.setEditable(true);
            s.setMaxWidth(Double.MAX_VALUE);
        }
        scheduler.getSelectionModel().select(0);
        background.setEditable(true);
        background.getSelectionModel().select(1);
        duration.setEditable(true);
        duration.getSelectionModel().select(1);
        for (ComboBox<?> c : List.of(scheduler, background, duration)) {
            c.setMaxWidth(Double.MAX_VALUE);
        }
        GridPane g = FormGrid.of();
        g.addRow(0, ReportView.key("Nodes"), nodes, ReportView.key("Scheduler"), scheduler);
        g.addRow(1, ReportView.key("Workloads"), workloads, ReportView.key("Instances each"), instances);
        g.addRow(2, ReportView.key("Background"), background, ReportView.key("Duration"), duration);
        g.addRow(3, ReportView.key("Seed"), seed);
        simulate.getStyleClass().add(Styles.ACCENT);
        simulate.setMinWidth(Region.USE_PREF_SIZE);
        simulate.setOnAction(e -> runCluster());
        Label note = new Label("Places svc-1..svc-N on simulated nodes with the chosen scheduler and runs them in "
                + "virtual time with the background failures. CPU and memory are simulated estimates.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(note, Priority.ALWAYS);
        HBox actions = new HBox(14, simulate, note);
        actions.setAlignment(Pos.CENTER_LEFT);
        return DashboardPage.panel("Simulated cluster", "Worker nodes with estimated CPU and memory.",
                new VBox(12, g, error, actions));
    }

    private void showError(String m) {
        error.setText(m);
        error.setVisible(m != null);
        error.setManaged(m != null);
    }

    /** For snapshots and first use: runs the simulation with the form's values. */
    public void runCluster() {
        SimulationSetup s;
        Duration d;
        try {
            s = new SimulationSetup(seed.getValue(), nodes.getValue(), 0, 0, scheduler.getValue(), workloads.getValue(),
                    instances.getValue(), FormGrid.text(background), Duration.ofSeconds(2));
            d = Durations.parse(FormGrid.text(duration));
            if (d.isZero() || d.isNegative() || d.compareTo(Duration.ofHours(2)) > 0) {
                throw new IllegalArgumentException("duration must be between 1s and 2h");
            }
        } catch (IllegalArgumentException e) {
            showError(e.getMessage());
            return;
        }
        showError(null);
        simulate.setDisable(true);
        ctx.jobs().run("Simulating " + s.nodes() + " nodes for " + Durations.format(d) + "...",
                p -> SimRuns.cluster(s, "backoff:initial=1s,max=30s,attempts=5", d,
                        f -> p.update("Simulating... " + Math.round(f * 100) + "%", f), p::cancelled),
                r -> {
                    simulate.setDisable(false);
                    showCluster(r, s, d);
                },
                err -> {
                    simulate.setDisable(false);
                    if (!(err instanceof java.util.concurrent.CancellationException)) {
                        showError(err.getMessage());
                    }
                });
    }

    private void showCluster(SimRuns.ClusterRun r, SimulationSetup s, Duration d) {
        Node numbers = Metric.row(List.of(
                Metric.of(Long.toString(r.placed()), "Placements"),
                Metric.of(Long.toString(r.rejected()), "Rejected (no room)"),
                Metric.of(String.format(Locale.ROOT, "%.2f", r.meanImbalance()), "Mean load imbalance"),
                Metric.of(Integer.toString(r.nodes().size()), "Nodes")));
        List<Node> cards = r.nodes().stream().map(n -> (Node) new NodeCard(n)).toList();
        Label title = new Label("Simulated estimates after " + Durations.format(d) + " (" + s.scheduler() + ", seed "
                + s.seed() + "). Meters: CPU and memory assigned at the end of the run; amber from 85%, red over capacity.");
        title.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        title.setWrapText(true);
        title.setMinHeight(Region.USE_PREF_SIZE);
        clusterResult.getChildren().setAll(DashboardPage.panel("Result", "Simulated estimates.", new VBox(10, numbers, title)),
                new ResponsiveColumns(16, cards, List.of(new ResponsiveColumns.Breakpoint(900, 50, 50))));
    }

    // ------------------------------------------------------------------ scheduler comparison

    private Node schedulerCard() {
        GridPane g = FormGrid.of();
        g.addRow(0, ReportView.key("Nodes"), schedNodes, ReportView.key("Requests"), requests);
        g.addRow(1, ReportView.key("First seed"), schedSeed, ReportView.key("Runs"), schedRuns);
        compare.getStyleClass().add(Styles.ACCENT);
        compare.setMinWidth(Region.USE_PREF_SIZE);
        compare.setOnAction(e -> runSchedulers());
        Label note = new Label("Places the same random requests with round-robin, least-loaded and bin-packing, once "
                + "per seed. Placement only (no failures); the numbers are simulated estimates.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(note, Priority.ALWAYS);
        HBox actions = new HBox(14, compare, note);
        actions.setAlignment(Pos.CENTER_LEFT);
        return DashboardPage.panel("Compare schedulers", "Which scheduler uses the nodes best?", new VBox(12, g, actions));
    }

    /** For snapshots and first use: compares the schedulers with the form's values. */
    public void runSchedulers() {
        int n = schedNodes.getValue();
        int req = requests.getValue();
        long sd = schedSeed.getValue();
        int k = schedRuns.getValue();
        String id = "schedulers-" + n + "nodes-" + req + "req-seed" + sd + (k > 1 ? "-" + k + "runs" : "");
        compare.setDisable(true);
        ctx.jobs().run("Comparing schedulers...", p -> SimRuns.schedulers(n, req, sd, k, id), report -> {
            compare.setDisable(false);
            showSchedulers(report, null);
        }, err -> {
            compare.setDisable(false);
            ctx.toasts().error(err.getMessage());
        });
    }

    private void showSchedulers(SchedulingReport report, Path file) {
        Node view = ReportView.scheduling(ctx, report, file);
        if (file != null) {
            schedResult.getChildren().setAll(view);
            return;
        }
        Button save = new Button("Save as report", new LucideIcon(Lucide.ARROW_DOWN_TO_LINE));
        save.setOnAction(e -> {
            OrchestrationService s = ctx.connection().openService();
            if (s == null) {
                return;
            }
            Path dir = s.store().dataDir().resolve("reports");
            ctx.jobs().run("Saving report...", p -> {
                String id = ComparisonReport.freeId(dir, report.id());
                SchedulingReport named = new SchedulingReport(id, report.createdAt(), report.configuration(), report.rows());
                return new Saved(named, named.write(dir).get(0));
            }, saved -> {
                ctx.toasts().success("Saved as " + saved.file().getFileName() + " (see Reports).");
                showSchedulers(saved.report(), saved.file());
            }, err -> ctx.toasts().error("Could not save: " + err.getMessage()));
        });
        schedResult.getChildren().setAll(view, save);
    }

    private record Saved(SchedulingReport report, Path file) {
    }
}
