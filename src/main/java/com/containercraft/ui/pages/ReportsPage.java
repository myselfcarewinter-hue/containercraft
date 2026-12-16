package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.control.OrchestrationService;
import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.SchedulingReport;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.components.EmptyState;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;
import com.containercraft.ui.model.ReportModel;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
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
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Reports (spec Module N; Phase 7/8 reports): every report saved in the data folder's {@code reports}
 * folder (by Policy comparison, Chaos Lab, Nodes or the shell), newest first, plus any report file you
 * open (for example {@code experiments/results}). A strategy comparison shows its settings, a
 * recommendation for a goal you pick, bar charts and all metrics; a scheduler comparison shows its
 * charts and runs. "Export SVG charts" writes the same charts as the {@code chart} command.
 */
public final class ReportsPage {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final AppContext ctx;
    private final StackPane root = new StackPane();
    private final SplitPane split = new SplitPane();
    private final ObservableList<ReportModel.Entry> rows = FXCollections.observableArrayList();
    private final TableView<ReportModel.Entry> table = new TableView<>(rows);
    private final StackPane detail = new StackPane();
    private final VBox detailBox = new VBox();
    private Path opened;                                       // a file opened from elsewhere, shown on top

    public ReportsPage(AppContext ctx) {
        this.ctx = ctx;
        buildTable();
        BorderPane list = new BorderPane(table);
        list.setTop(toolbar());
        BorderPane.setMargin(table, new Insets(12, 0, 0, 0));
        list.getStyleClass().addAll("panel", "compact-card");

        ScrollPane scroll = new ScrollPane(detailBox);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("detail-scroll");
        detailBox.setPadding(new Insets(0, 6, 24, 16));
        detail.getChildren().setAll(scroll);

        split.getItems().setAll(list, detail);
        split.setDividerPositions(0.40);
        split.getStyleClass().add("workloads-split");
        SplitPane.setResizableWithParent(list, false);
        root.widthProperty().addListener((o, a, w) -> {
            Orientation want = w.doubleValue() < 900 ? Orientation.VERTICAL : Orientation.HORIZONTAL;
            if (split.getOrientation() != want) {
                split.setOrientation(want);
                split.setDividerPositions(want == Orientation.VERTICAL ? 0.3 : 0.40);
                detailBox.setPadding(want == Orientation.VERTICAL ? new Insets(16, 6, 24, 0) : new Insets(0, 6, 24, 16));
            }
        });
        root.getChildren().setAll(split);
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

    private Node toolbar() {
        Button refresh = new Button(null, new LucideIcon(Lucide.REFRESH_CW));
        refresh.getStyleClass().add(Styles.BUTTON_ICON);
        refresh.setTooltip(new Tooltip("List the reports folder again"));
        refresh.setOnAction(e -> reload());
        Button open = new Button("Open a report file...", new LucideIcon(Lucide.FOLDER));
        open.setOnAction(e -> openFile());
        Button folder = new Button(null, new LucideIcon(Lucide.EXTERNAL_LINK));
        folder.getStyleClass().add(Styles.BUTTON_ICON);
        folder.setTooltip(new Tooltip("Open the reports folder"));
        folder.setOnAction(e -> reportsDir().ifPresent(d -> ctx.host().showDocument(d.toUri().toString())));
        javafx.scene.layout.Region gap = new javafx.scene.layout.Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox bar = new HBox(8, open, gap, folder, refresh);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private void buildTable() {
        TableColumn<ReportModel.Entry, String> title = new TableColumn<>("Report");
        title.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().title()));
        title.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(String s, boolean empty) {
                super.updateItem(s, empty);
                ReportModel.Entry e = empty ? null : getTableRow().getItem();
                if (empty || e == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Label t = new Label(e.title());
                t.getStyleClass().add("glance-name");
                Label sub = new Label(e.summary());
                sub.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
                sub.setMinWidth(0);
                Label tag = new Label(switch (e.kind()) {
                    case STRATEGIES -> "Strategies";
                    case SCHEDULERS -> "Schedulers";
                    case UNREADABLE -> "Unreadable";
                });
                tag.getStyleClass().addAll("replay-kind", switch (e.kind()) {
                    case STRATEGIES -> "replay-sim";
                    case SCHEDULERS -> "kind-schedulers";
                    case UNREADABLE -> "kind-bad";
                });
                tag.setMinWidth(Region.USE_PREF_SIZE);
                HBox line = new HBox(6, tag, sub);
                line.setAlignment(Pos.CENTER_LEFT);
                setGraphic(new VBox(3, t, line));
                setText(null);
                setTooltip(new Tooltip(e.file().toString() + "\n" + e.summary()));
            }
        });
        TableColumn<ReportModel.Entry, String> when = new TableColumn<>("Created");
        when.setCellValueFactory(c -> new ReadOnlyStringWrapper(c.getValue().kind() == ReportModel.Kind.UNREADABLE
                ? "-" : WHEN.format(c.getValue().created())));
        title.setMinWidth(200);
        when.setMinWidth(96);
        when.setMaxWidth(96);
        table.getColumns().setAll(List.of(title, when));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        table.setFixedCellSize(56);
        Label empty = new Label("No reports yet. Policy comparison, Chaos Lab and Nodes save them here.");
        empty.getStyleClass().add(Styles.TEXT_MUTED);
        empty.setWrapText(true);
        table.setPlaceholder(empty);
        table.getSelectionModel().selectedItemProperty().addListener((o, a, e) -> {
            if (e != null) {
                show(e.file());
            }
        });
    }

    private java.util.Optional<Path> reportsDir() {
        OrchestrationService s = ctx.connection().openService();
        return s == null ? java.util.Optional.empty() : java.util.Optional.of(s.store().dataDir().resolve("reports"));
    }

    /** Lists the reports folder in the background; keeps the selection. */
    public void reload() {
        java.util.Optional<Path> dir = reportsDir();
        if (dir.isEmpty()) {
            return;
        }
        ctx.jobs().quiet(p -> ReportModel.list(dir.get()), list -> {
            Path keep = table.getSelectionModel().getSelectedItem() == null ? null
                    : table.getSelectionModel().getSelectedItem().file();
            List<ReportModel.Entry> all = new java.util.ArrayList<>(list);
            if (opened != null && all.stream().noneMatch(x -> x.file().equals(opened))) {
                all.add(0, ReportModel.read(opened));
            }
            rows.setAll(all);
            if (rows.isEmpty()) {
                detailBox.getChildren().setAll(new EmptyState(Lucide.CHART_COLUMN, "No reports yet",
                        "Compare strategies on the Policy comparison or Chaos Lab page, or compare schedulers on the "
                                + "Nodes page: each saves a report that shows up here. You can also open a report "
                                + "file, e.g. from experiments/results.", List.of("Charts", "Recommendation", "SVG export")));
                return;
            }
            ReportModel.Entry select = rows.stream().filter(x -> x.file().equals(keep)).findFirst().orElse(rows.get(0));
            table.getSelectionModel().select(select);
        }, err -> ctx.toasts().error("Could not list the reports: " + err.getMessage()));
    }

    private void openFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Open a Container Craft report");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Report (*.json)", "*.json"));
        File experiments = Path.of("experiments", "results").toFile();
        if (experiments.isDirectory()) {
            fc.setInitialDirectory(experiments.getAbsoluteFile());
        }
        File f = fc.showOpenDialog(ctx.stage());
        if (f != null) {
            opened = f.toPath().toAbsolutePath();
            reload();
            rows.stream().filter(x -> x.file().equals(opened)).findFirst().ifPresent(x -> table.getSelectionModel().select(x));
        }
    }

    /** Reads one report file in the background and shows it. */
    private void show(Path file) {
        ctx.jobs().quiet(p -> {
            if (SchedulingReport.isSchedulingReport(file)) {
                return (Object) SchedulingReport.read(file);
            }
            return (Object) ComparisonReport.read(file);
        }, r -> {
            ReportModel.Entry sel = table.getSelectionModel().getSelectedItem();
            if (sel == null || !sel.file().equals(file)) {
                return;                                        // another report was picked meanwhile
            }
            Node view = r instanceof SchedulingReport s ? ReportView.scheduling(ctx, s, file)
                    : ReportView.comparison(ctx, (ComparisonReport) r, file);
            detailBox.getChildren().setAll(view);
        }, err -> detailBox.getChildren().setAll(new EmptyState(Lucide.ALERT_TRIANGLE, "This report cannot be read",
                file.getFileName() + ": " + err.getMessage(), List.of())));
    }
}
