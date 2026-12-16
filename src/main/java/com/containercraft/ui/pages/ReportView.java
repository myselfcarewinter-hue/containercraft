package com.containercraft.ui.pages;

import atlantafx.base.theme.Styles;
import com.containercraft.cli.ChartCli;
import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.RecommendationEngine;
import com.containercraft.evaluation.SchedulingReport;
import com.containercraft.ui.AppContext;
import com.containercraft.ui.components.HBarChart;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;
import com.containercraft.ui.components.ResponsiveColumns;
import com.containercraft.ui.model.PolicyCharts;
import com.containercraft.ui.model.PolicyForm;
import com.containercraft.ui.model.ReportModel;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Shows a saved report: a strategy comparison (settings, a recommendation for a goal you pick, four
 * bar charts, the metrics table) or a scheduler comparison (four bar charts and a table). Used by the
 * Reports page and for the results of Chaos Lab and Nodes. Everything shown is read from the report.
 */
final class ReportView {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private ReportView() {
    }

    // ------------------------------------------------------------------ strategy comparison

    /** @param file the report's file, or null if it was not saved (then no export button) */
    static Node comparison(AppContext ctx, ComparisonReport r, Path file) {
        VBox box = new VBox(16);
        box.setMinHeight(Region.USE_PREF_SIZE);

        GridPane cfg = new GridPane();
        cfg.setHgap(14);
        cfg.setVgap(6);
        int row = 0;
        cfg.addRow(row++, key("What"), value(ReportModel.kindLabel(r.kind()) + ": " + r.scenario()));
        cfg.addRow(row++, key("Created"), value(WHEN.format(r.createdAt())));
        cfg.addRow(row++, key("Runs"), value(r.seeds().size() + " per strategy (seeds " + seeds(r.seeds()) + ")"));
        for (Map.Entry<String, String> e : r.configuration().entrySet()) {
            cfg.addRow(row++, key(cap(e.getKey())), value(e.getValue()));
        }
        VBox notes = new VBox(2);
        for (String n : r.notes()) {
            Label l = new Label(n);
            l.getStyleClass().addAll(Styles.TEXT_MUTED, Styles.TEXT_SMALL);
            l.setWrapText(true);
            l.setMinHeight(Region.USE_PREF_SIZE);
            notes.getChildren().add(l);
        }
        box.getChildren().add(DashboardPage.panel(r.id(), "Simulated: every number is from the simulation, "
                + "not a measurement of real processes.", new VBox(10, cfg, notes)));

        // Recommendation for a goal the reader picks: recomputed from the report, nothing changes.
        ComboBox<String> goal = new ComboBox<>(FXCollections.observableArrayList(PolicyForm.GOALS.keySet()));
        goal.getSelectionModel().select(0);
        VBox result = new VBox(16);
        Runnable show = () -> result.getChildren().setAll(recommendation(r, goal.getValue()));
        goal.setOnAction(e -> show.run());
        show.run();
        Label gl = new Label("Goal");
        gl.getStyleClass().add("field-label");
        HBox goalRow = new HBox(10, gl, goal);
        goalRow.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().addAll(goalRow, result);

        box.getChildren().add(DashboardPage.panel("All metrics", "Means over the runs; \"-\" = not applicable.",
                table(ReportModel.rows(r), List.of(
                        col("Strategy", ReportModel.StrategyRow::strategy, 200, true),
                        col("Downtime", ReportModel.StrategyRow::downtime, 76, false),
                        col("Availability", ReportModel.StrategyRow::availability, 90, false),
                        col("Failures", ReportModel.StrategyRow::failures, 66, false),
                        col("Restarts", ReportModel.StrategyRow::restarts, 66, false),
                        col("Wasted", ReportModel.StrategyRow::wasted, 60, false),
                        col("Loops", ReportModel.StrategyRow::crashLoops, 54, false),
                        col("MTTR", ReportModel.StrategyRow::mttr, 64, false),
                        col("Success", ReportModel.StrategyRow::success, 66, false)))));
        if (file != null) {
            box.getChildren().add(exportRow(ctx, file));
        }
        return box;
    }

    private static List<Node> recommendation(ComparisonReport r, String goalName) {
        RecommendationEngine.Recommendation rec;
        try {
            rec = new RecommendationEngine().recommend(r, PolicyForm.GOALS.get(goalName), null);
        } catch (IllegalArgumentException e) {
            Label l = new Label("No recommendation for this goal: " + e.getMessage());
            l.getStyleClass().add("why-warning");
            l.setWrapText(true);
            return List.of(l);
        }
        VBox why = new VBox(4);
        for (String line : rec.explanation()) {
            Label l = new Label(line);
            l.setWrapText(true);
            l.setMinHeight(Region.USE_PREF_SIZE);
            if (line.startsWith("Recommended:")) {
                l.getStyleClass().addAll("text-bold", "why-headline");
            } else if (line.startsWith("-")) {
                l.getStyleClass().add(Styles.TEXT_MUTED);
            } else if (line.startsWith("Warning")) {
                l.getStyleClass().add("why-warning");
            }
            why.getChildren().add(l);
        }
        List<Node> out = new ArrayList<>();
        out.add(DashboardPage.panel("Best for \"" + goalName + "\"", "Weighted score of measured metrics, not machine "
                + "learning. To apply a strategy to a real workload, use Policy comparison.", why));
        out.add(charts(PolicyCharts.of(r, rec)));
        return out;
    }

    // ------------------------------------------------------------------ scheduler comparison

    static Node scheduling(AppContext ctx, SchedulingReport r, Path file) {
        VBox box = new VBox(16);
        box.setMinHeight(Region.USE_PREF_SIZE);
        GridPane cfg = new GridPane();
        cfg.setHgap(14);
        cfg.setVgap(6);
        int row = 0;
        cfg.addRow(row++, key("Created"), value(WHEN.format(r.createdAt())));
        for (Map.Entry<String, String> e : r.configuration().entrySet()) {
            cfg.addRow(row++, key(cap(e.getKey())), value(e.getValue()));
        }
        box.getChildren().add(DashboardPage.panel(r.id(), "Scheduler comparison: simulated placement, "
                + "estimates only.", cfg));
        box.getChildren().add(charts(ReportModel.schedulingCharts(r)));
        List<SchedulingReport.Row> rows = r.rows();
        box.getChildren().add(DashboardPage.panel("Every run", "One row per scheduler and seed.", table(rows, List.of(
                col("Seed", x -> Long.toString(x.seed()), 60, false),
                col("Scheduler", SchedulingReport.Row::scheduler, 110, true),
                col("Placed", x -> x.placed() + " / " + x.requested(), 70, false),
                col("CPU use", x -> pct(x.meanCpuUtilization()), 70, false),
                col("Memory use", x -> pct(x.meanMemoryUtilization()), 84, false),
                col("Imbalance", x -> String.format(Locale.ROOT, "%.2f", x.loadImbalance()), 80, false),
                col("Time / request", x -> String.format(Locale.ROOT, "%.1f µs", x.avgSchedulingMicros()), 100, false)))));
        if (file != null) {
            box.getChildren().add(exportRow(ctx, file));
        }
        return box;
    }

    // ------------------------------------------------------------------ shared pieces

    static Node charts(List<PolicyCharts.Chart> charts) {
        List<Node> panels = new ArrayList<>();
        for (PolicyCharts.Chart c : charts) {
            HBarChart chart = new HBarChart();
            chart.setBars(c.bars());
            panels.add(DashboardPage.panel(c.title(), c.hint(), chart));
        }
        return new ResponsiveColumns(16, panels, List.of(new ResponsiveColumns.Breakpoint(900, 50, 50)));
    }

    /** "Export SVG charts" (same charts as the {@code chart} command) and "Open folder". */
    private static Node exportRow(AppContext ctx, Path file) {
        Button export = new Button("Export SVG charts", new LucideIcon(Lucide.ARROW_DOWN_TO_LINE));
        export.setOnAction(e -> ctx.jobs().run("Writing SVG charts...", p -> {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int code = ChartCli.chart(new String[]{file.toString()}, new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            if (code != 0) {
                throw new IllegalStateException(err.toString(StandardCharsets.UTF_8).trim());
            }
            return file.toAbsolutePath().getParent().resolve("charts");
        }, dir -> {
            ctx.toasts().success("SVG charts written to " + dir);
            ctx.host().showDocument(dir.toUri().toString());
        }, err -> ctx.toasts().error("Could not write the charts: " + err.getMessage())));
        Button open = new Button("Open folder", new LucideIcon(Lucide.FOLDER));
        open.getStyleClass().add(Styles.FLAT);
        open.setOnAction(e -> ctx.host().showDocument(file.toAbsolutePath().getParent().toUri().toString()));
        Label name = new Label(file.getFileName().toString());
        name.getStyleClass().addAll("mono", Styles.TEXT_MUTED);
        HBox row = new HBox(10, export, open, name);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    record Col<T>(String title, Function<T, String> value, double min, boolean mono) {
    }

    static <T> Col<T> col(String title, Function<T, String> value, double min, boolean mono) {
        return new Col<>(title, value, min, mono);
    }

    /** A read-only table sized to its rows (no inner scrolling, the page scrolls). */
    static <T> TableView<T> table(List<T> rows, List<Col<T>> cols) {
        TableView<T> t = new TableView<>(FXCollections.observableArrayList(rows));
        for (Col<T> c : cols) {
            TableColumn<T, String> tc = new TableColumn<>(c.title());
            tc.setCellValueFactory(x -> new ReadOnlyStringWrapper(c.value().apply(x.getValue())));
            tc.setMinWidth(c.min());
            if (c.mono()) {
                tc.getStyleClass().add("mono-column");
            }
            t.getColumns().add(tc);
        }
        t.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        t.setFixedCellSize(36);
        t.setPrefHeight(36 * (rows.size() + 1) + 18);
        t.setMinHeight(Region.USE_PREF_SIZE);
        t.setMaxHeight(Region.USE_PREF_SIZE);
        t.getStyleClass().add(Styles.STRIPED);
        // A TableView swallows the mouse wheel even when it has nothing to scroll, so the page could
        // not be scrolled with the pointer over a table (hand test). Hand vertical scrolling to the page.
        t.addEventFilter(javafx.scene.input.ScrollEvent.SCROLL, e -> {
            if (e.getDeltaY() != 0 && t.getParent() != null) {
                e.consume();
                t.getParent().fireEvent(e.copyFor(t.getParent(), t.getParent()));
            }
        });
        return t;
    }

    static Label key(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("field-label");
        l.setMinWidth(Region.USE_PREF_SIZE);
        return l;
    }

    static Label value(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        GridPane.setHgrow(l, Priority.ALWAYS);
        return l;
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.0f%%", v * 100);
    }

    private static String seeds(List<Long> s) {
        if (s.isEmpty()) {
            return "-";
        }
        return s.size() == 1 ? Long.toString(s.get(0)) : s.get(0) + ".." + s.get(s.size() - 1);
    }
}
