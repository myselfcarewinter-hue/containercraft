package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.control.OrchestrationService;
import com.containercraft.control.WorkloadView;
import com.containercraft.model.Incident;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.Dialogs;
import com.containercraft.ui.Format;
import com.containercraft.ui.components.HBarChart;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;
import com.containercraft.ui.components.ResponsiveColumns;
import com.containercraft.ui.model.IncidentView;
import com.containercraft.ui.model.PolicyCharts;
import com.containercraft.ui.model.PolicyForm;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Policy comparison (spec Module N, Module L): choose a workload, one of its incidents and a goal,
 * tick the restart strategies to compare, and the app replays the incident under each of them in the
 * simulation, scores them and recommends one, with its reasons and four bar charts. Nothing changes
 * until the user approves the recommendation (confirmed), which goes through the service like the
 * shell's {@code approve}; Reject discards it. Every report is saved in {@code <data>/reports/}.
 */
public final class PolicyPage {

    private static final String LATEST = "Latest incident";

    private final AppContext ctx;
    private final ScrollPane root;
    private final ComboBox<String> workload = new ComboBox<>();
    private final ComboBox<String> incident = new ComboBox<>();
    private final ComboBox<String> goal = new ComboBox<>();
    private final List<CheckBox> offered = new ArrayList<>();
    private final TextField extra = new TextField();
    private final Label formError = new Label();
    private final Button compare = new Button("Compare strategies", new LucideIcon(Lucide.PLAY));
    private final VBox decision = new VBox(12);
    private final VBox results = new VBox(16);
    private List<Incident> incidents = List.of();
    private String presetIncident;

    public PolicyPage(AppContext ctx) {
        this.ctx = ctx;
        decision.getStyleClass().add("panel");
        decision.setMinHeight(Region.USE_PREF_SIZE);
        VBox column = new VBox(16, form(), decision, results);
        column.setMinHeight(Region.USE_PREF_SIZE);
        root = new ScrollPane(column);
        root.setFitToWidth(true);
        root.getStyleClass().add("page-scroll");

        ctx.live().snapshot().addListener((o, a, s) -> updateWorkloads(s.workloads()));
        updateWorkloads(ctx.live().current().workloads());
        root.sceneProperty().addListener((o, a, s) -> {
            if (s != null) {
                loadIncidents();
                showPending();
            }
        });
        showPending();
    }

    public Node node() {
        return root;
    }

    // ------------------------------------------------------------------ form

    private Node form() {
        workload.setPromptText("Choose a workload");
        workload.setMaxWidth(Double.MAX_VALUE);
        workload.setOnAction(e -> loadIncidents());
        incident.setMaxWidth(Double.MAX_VALUE);
        goal.getItems().setAll(PolicyForm.GOALS.keySet());
        goal.getSelectionModel().select(0);
        goal.setMaxWidth(Double.MAX_VALUE);
        goal.setTooltip(new Tooltip("Balanced weighs downtime 40%, wasted restarts 30%, recovery success 30%."));

        FlowPane boxes = new FlowPane(16, 8);
        for (String s : PolicyForm.OFFERED) {
            CheckBox c = new CheckBox(s);
            c.getStyleClass().add("mono");
            c.setSelected(!s.equals("on-failure"));
            offered.add(c);
            boxes.getChildren().add(c);
        }
        extra.setPromptText("Optional: one more, e.g. backoff:initial=2s,max=1m,attempts=8");
        extra.getStyleClass().add("mono");
        formError.getStyleClass().add("field-error");
        formError.setWrapText(true);
        formError.setMinHeight(Region.USE_PREF_SIZE);
        formError.setVisible(false);
        formError.setManaged(false);

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(12);
        grid.addRow(0, label("Workload"), workload, label("Incident"), incident);
        grid.addRow(1, label("Goal"), goal);
        grid.add(label("Compare with"), 0, 2);
        grid.add(boxes, 1, 2, 3, 1);
        grid.add(extra, 1, 3, 3, 1);
        javafx.scene.layout.ColumnConstraints c0 = new javafx.scene.layout.ColumnConstraints();
        javafx.scene.layout.ColumnConstraints c1 = new javafx.scene.layout.ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        c1.setPercentWidth(36);
        javafx.scene.layout.ColumnConstraints c2 = new javafx.scene.layout.ColumnConstraints();
        javafx.scene.layout.ColumnConstraints c3 = new javafx.scene.layout.ColumnConstraints();
        c3.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().setAll(c0, c1, c2, c3);

        compare.getStyleClass().add(Styles.ACCENT);
        compare.setMinWidth(Region.USE_PREF_SIZE);
        compare.setDefaultButton(false);
        compare.setOnAction(e -> run());
        compare.disableProperty().bind(workload.valueProperty().isNull());
        Label note = new Label("The current strategy and the one in force during the incident are always included. "
                + "Each strategy replays the incident in the simulation: the numbers are estimates, and nothing "
                + "changes until you approve.");
        note.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        HBox.setHgrow(note, Priority.ALWAYS);
        HBox actions = new HBox(14, compare, note);
        actions.setAlignment(Pos.CENTER_LEFT);
        return DashboardPage.panel("Compare restart strategies",
                "Which strategy would have handled this incident best?", new VBox(14, grid, formError, actions));
    }

    private static Label label(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("field-label");
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    private void updateWorkloads(List<WorkloadView> views) {
        List<String> names = views.stream().map(WorkloadView::name).sorted().toList();
        if (!workload.getItems().equals(names)) {
            String keep = workload.getValue();
            workload.getItems().setAll(names);
            if (keep != null && names.contains(keep)) {
                workload.setValue(keep);
            }
        }
    }

    /** Opens the page for one workload and incident (from the Incidents page). */
    public void preset(String workloadName, String incidentId) {
        presetIncident = incidentId;
        if (!workload.getItems().contains(workloadName)) {
            workload.getItems().add(workloadName);
        }
        workload.setValue(workloadName);
        loadIncidents();
    }

    /** The chosen workload's incidents, newest first, read from the event log in the background. */
    private void loadIncidents() {
        String wl = workload.getValue();
        OrchestrationService s = ctx.connection().openService();
        if (wl == null || s == null) {
            incident.getItems().setAll(LATEST);
            incident.getSelectionModel().select(0);
            return;
        }
        ctx.jobs().quiet(p -> s.incidents(), list -> {
            if (!wl.equals(workload.getValue())) {
                return;
            }
            incidents = IncidentView.filter(list, wl, null);
            List<String> items = new ArrayList<>();
            items.add(LATEST);
            incidents.forEach(i -> items.add(i.id() + " · " + IncidentView.kind(i.kind()) + " · " + Format.time(i.start())));
            String keep = presetIncident != null ? presetIncident : selectedIncidentId().orElse(null);
            presetIncident = null;
            incident.getItems().setAll(items);
            incident.getSelectionModel().select(0);
            if (keep != null) {
                items.stream().filter(x -> x.startsWith(keep + " ")).findFirst().ifPresent(incident::setValue);
            }
        }, err -> ctx.toasts().error("Could not read the incidents: " + err.getMessage()));
    }

    private Optional<String> selectedIncidentId() {
        String v = incident.getValue();
        return v == null || v.equals(LATEST) ? Optional.empty() : Optional.of(v.substring(0, v.indexOf(' ')));
    }

    // ------------------------------------------------------------------ run and decide

    /** Runs the comparison and recommendation in the background (spec Module L). */
    public void run() {
        String wl = workload.getValue();
        if (wl == null) {
            return;
        }
        List<String> checked = offered.stream().filter(CheckBox::isSelected).map(CheckBox::getText).toList();
        PolicyForm.Choice choice = PolicyForm.choose(checked, extra.getText());
        formError.setVisible(choice.error().isPresent());
        formError.setManaged(choice.error().isPresent());
        if (choice.error().isPresent()) {
            formError.setText(choice.error().get());
            return;
        }
        var weights = PolicyForm.GOALS.get(goal.getValue());
        String incidentId = selectedIncidentId().orElse(null);
        OrchestrationService s = ctx.connection().openService();
        if (s == null) {
            return;
        }
        compare.disableProperty().unbind();
        compare.setDisable(true);
        ctx.jobs().run("Comparing " + (choice.alternatives().size() + 1) + "+ strategies for " + wl + "...",
                p -> s.recommend(wl, incidentId, choice.alternatives(), weights),
                r -> {
                    enableCompare();
                    showResult(r);
                    showPending();
                    ctx.live().refreshNow();
                },
                err -> {
                    enableCompare();
                    String m = err.getMessage() == null ? err.toString() : err.getMessage();
                    ctx.toasts().error(Character.toUpperCase(m.charAt(0)) + m.substring(1));
                });
    }

    private void enableCompare() {
        compare.disableProperty().bind(workload.valueProperty().isNull());
    }

    private void showResult(OrchestrationService.RecommendationResult r) {
        results.getChildren().clear();
        List<PolicyCharts.Chart> charts = PolicyCharts.of(r.report(), r.recommendation());
        List<Node> panels = new ArrayList<>();
        for (PolicyCharts.Chart c : charts) {
            HBarChart chart = new HBarChart();
            chart.setBars(c.bars());
            panels.add(DashboardPage.panel(c.title(), c.hint(), chart));
        }
        ResponsiveColumns grid = new ResponsiveColumns(16, panels, List.of(new ResponsiveColumns.Breakpoint(900, 50, 50)));

        VBox why = new VBox(4);
        for (String line : r.recommendation().explanation()) {
            Label l = new Label(line);
            l.setWrapText(true);
            l.setMinHeight(Region.USE_PREF_SIZE);
            // The headline sentence bold, the per-metric reasons muted, the rest plain.
            if (line.startsWith("Recommended:")) {
                l.getStyleClass().addAll("text-bold", "why-headline");
            } else if (line.startsWith("-")) {
                l.getStyleClass().add(Styles.TEXT_MUTED);
            } else if (line.startsWith("Warning")) {
                l.getStyleClass().add("why-warning");
            }
            why.getChildren().add(l);
        }
        Path report = r.files().isEmpty() ? null : r.files().get(0);
        Button open = new Button("Open reports folder", new LucideIcon(Lucide.FOLDER));
        open.getStyleClass().add(Styles.FLAT);
        open.setDisable(report == null);
        open.setOnAction(e -> ctx.host().showDocument(report.getParent().toUri().toString()));
        Label saved = new Label(report == null ? "" : "Saved as " + report.getFileName()
                + " (simulated replay of " + r.incidentId() + ", estimates).");
        saved.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        HBox foot = new HBox(10, saved, open);
        foot.setAlignment(Pos.CENTER_LEFT);
        results.getChildren().addAll(DashboardPage.panel("Why",
                "Scores are min-max normalized per metric and weighted by the goal (" + goal.getValue() + ").", why), grid, foot);
    }

    /** The pending recommendation (if any) with Approve / Reject; read in the background. */
    private void showPending() {
        OrchestrationService s = ctx.connection().openService();
        if (s == null) {
            return;
        }
        ctx.jobs().quiet(p -> s.pendingRecommendation(), this::fillDecision, err -> { });
    }

    private void fillDecision(Optional<OrchestrationService.PendingRecommendation> pending) {
        decision.getChildren().clear();
        if (pending.isEmpty()) {
            LucideIcon ok = new LucideIcon(Lucide.CHECK_CIRCLE);
            ok.getStyleClass().add("icon-success");
            Label l = new Label(results.getChildren().isEmpty()
                    ? "No recommendation is waiting. Compare strategies above to get one."
                    : "Nothing to approve: the current strategy is already the best for this goal, or the decision was made.", ok);
            l.setWrapText(true);
            l.getStyleClass().add(Styles.TEXT_MUTED);
            decision.getChildren().add(l);
            decision.getStyleClass().remove("decision-pending");
            return;
        }
        OrchestrationService.PendingRecommendation p = pending.get();
        if (!decision.getStyleClass().contains("decision-pending")) {
            decision.getStyleClass().add("decision-pending");
        }
        Label t = new Label("Recommendation for " + p.workload());
        t.getStyleClass().add("card-title");
        Label to = new Label(p.to());
        to.getStyleClass().addAll("mono", "decision-to");
        Label from = new Label("instead of " + p.from());
        from.getStyleClass().addAll("mono", Styles.TEXT_MUTED);
        Label info = new Label("Approving changes the workload's restart strategy from the next failure on; running "
                + "instances keep running. Report " + p.reportId() + ".");
        info.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
        info.setWrapText(true);
        info.setMinHeight(Region.USE_PREF_SIZE);
        Button approve = new Button("Approve", new LucideIcon(Lucide.CHECK));
        approve.getStyleClass().add(Styles.SUCCESS);
        approve.setOnAction(e -> approve(p));
        Button reject = new Button("Reject", new LucideIcon(Lucide.X));
        reject.setOnAction(e -> reject(p));
        HBox buttons = new HBox(10, approve, reject);
        decision.getChildren().addAll(t, new VBox(2, to, from), info, buttons);
    }

    private void approve(OrchestrationService.PendingRecommendation p) {
        if (!Dialogs.confirm(ctx.stage(), "Approve recommendation", "Change the restart strategy of " + p.workload() + "?",
                "From: " + p.from() + "\nTo: " + p.to() + "\n\nIt applies from the next failure. You can change it again "
                        + "on the Workloads page.", "Change strategy", false)) {
            return;
        }
        OrchestrationService s = ctx.connection().openService();
        ctx.jobs().run("Approving...", x -> s.approveRecommendation(), msg -> {
            ctx.toasts().success(Character.toUpperCase(msg.charAt(0)) + msg.substring(1));
            ctx.live().refreshNow();
            showPending();
        }, err -> {
            ctx.toasts().error(err.getMessage());
            showPending();
        });
    }

    private void reject(OrchestrationService.PendingRecommendation p) {
        OrchestrationService s = ctx.connection().openService();
        ctx.jobs().run("Rejecting...", x -> s.rejectRecommendation(), msg -> {
            ctx.toasts().info(Character.toUpperCase(msg.charAt(0)) + msg.substring(1));
            showPending();
        }, err -> {
            ctx.toasts().error(err.getMessage());
            showPending();
        });
    }
}
