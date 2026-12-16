package com.containercraft.ui.components;

import com.containercraft.ui.Format;
import com.containercraft.ui.model.History;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.LineTo;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.Path;
import javafx.scene.shape.Polyline;

import java.util.ArrayList;
import java.util.List;

/**
 * "Instances up" over the last minutes: the running instances as a filled step line, the desired
 * count as a dashed line, one y axis (whole instances) and local times below. Hovering shows a
 * crosshair and the exact numbers of the nearest sample. Drawn with shapes, so every color comes from
 * {@code app.css}. Only samples this app observed are drawn; nothing before the first one.
 */
public final class InstancesChart extends VBox {

    private static final double LEFT = 34, BOTTOM = 22, TOP = 8, RIGHT = 8;

    private final Pane plot = new Pane();
    private final Path area = new Path();
    private final Polyline upLine = new Polyline();
    private final Polyline desiredLine = new Polyline();
    private final Line cross = new Line();
    private final Circle dot = new Circle(4.5);
    private final Label tip = new Label();
    private List<History.Sample> samples = List.of();

    public InstancesChart() {
        getStyleClass().add("instances-chart");
        area.getStyleClass().add("chart-up-area");
        upLine.getStyleClass().add("chart-up-line");
        desiredLine.getStyleClass().add("chart-desired-line");
        cross.getStyleClass().add("chart-cross");
        dot.getStyleClass().add("chart-dot");
        tip.getStyleClass().add("chart-tip");
        for (javafx.scene.Node n : new javafx.scene.Node[]{area, upLine, desiredLine, cross, dot, tip}) {
            n.setManaged(false);
        }
        hideHover();
        plot.getChildren().addAll(area, desiredLine, upLine, cross, dot, tip);
        plot.setMinHeight(180);
        plot.setPrefHeight(220);
        plot.widthProperty().addListener(o -> redraw());
        plot.heightProperty().addListener(o -> redraw());
        plot.setOnMouseMoved(e -> hover(e.getX()));
        plot.setOnMouseExited(e -> hideHover());

        getChildren().addAll(legend(), plot);
        setSpacing(8);
    }

    private static HBox legend() {
        Region up = new Region();
        up.getStyleClass().add("legend-up");
        Region desired = new Region();
        desired.getStyleClass().add("legend-desired");
        Label l1 = new Label("Running", up);
        Label l2 = new Label("Desired", desired);
        l1.getStyleClass().add("legend-label");
        l2.getStyleClass().add("legend-label");
        HBox box = new HBox(16, l1, l2);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    public void setSamples(List<History.Sample> samples) {
        this.samples = List.copyOf(samples);
        redraw();
    }

    private int maxY() {
        int m = 1;
        for (History.Sample s : samples) {
            m = Math.max(m, Math.max(s.up(), s.desired()));
        }
        return m;
    }

    private double x(int i, double w) {
        int n = samples.size();
        return LEFT + (n < 2 ? 0 : (w - LEFT - RIGHT) * i / (n - 1));
    }

    private double y(double v, int max, double h) {
        return TOP + (h - TOP - BOTTOM) * (1 - v / max);
    }

    private void redraw() {
        double w = plot.getWidth();
        double h = plot.getHeight();
        plot.getChildren().removeIf(n -> n.getStyleClass().contains("chart-axis"));
        area.getElements().clear();
        upLine.getPoints().clear();
        desiredLine.getPoints().clear();
        if (w <= LEFT + RIGHT || h <= TOP + BOTTOM) {
            return;
        }
        int max = maxY();
        int step = Math.max(1, (int) Math.ceil(max / 4.0));
        List<javafx.scene.Node> added = new ArrayList<>();
        for (int v = 0; v <= max; v += step) {
            double yy = y(v, max, h);
            Line grid = new Line(LEFT, yy, w - RIGHT, yy);
            grid.getStyleClass().addAll("chart-axis", v == 0 ? "chart-baseline" : "chart-grid");
            Label l = new Label(Integer.toString(v));
            l.getStyleClass().addAll("chart-axis", "chart-tick");
            l.setLayoutX(0);
            l.setLayoutY(yy - 8);
            l.setMinWidth(LEFT - 8);
            l.setAlignment(Pos.CENTER_RIGHT);
            added.add(grid);
            added.add(l);
        }
        if (samples.size() < 2) {
            Label wait = new Label(samples.isEmpty() ? "Collecting data..." : "Collecting data: the chart starts after the next update.");
            wait.getStyleClass().addAll("chart-axis", "chart-tick");
            wait.setLayoutX(LEFT + 8);
            wait.setLayoutY(TOP + 4);
            added.add(wait);
            plot.getChildren().addAll(0, added);
            return;
        }
        int n = samples.size();
        // Time labels: first, middle, last.
        for (int i : new int[]{0, n / 2, n - 1}) {
            Label t = new Label(Format.time(samples.get(i).at()));
            t.getStyleClass().addAll("chart-axis", "chart-tick");
            double xx = x(i, w);
            t.setLayoutX(i == 0 ? xx : i == n - 1 ? xx - 56 : xx - 28);
            t.setLayoutY(h - BOTTOM + 4);
            added.add(t);
        }
        plot.getChildren().addAll(0, added);

        // Step lines: the value holds until the next sample.
        double base = y(0, max, h);
        area.getElements().add(new MoveTo(x(0, w), base));
        for (int i = 0; i < n; i++) {
            History.Sample s = samples.get(i);
            double xx = x(i, w);
            double yu = y(s.up(), max, h);
            double yd = y(s.desired(), max, h);
            if (i > 0) {
                upLine.getPoints().addAll(xx, y(samples.get(i - 1).up(), max, h));
                desiredLine.getPoints().addAll(xx, y(samples.get(i - 1).desired(), max, h));
                area.getElements().add(new LineTo(xx, y(samples.get(i - 1).up(), max, h)));
            }
            upLine.getPoints().addAll(xx, yu);
            desiredLine.getPoints().addAll(xx, yd);
            area.getElements().add(new LineTo(xx, yu));
        }
        area.getElements().add(new LineTo(x(n - 1, w), base));
        area.getElements().add(new javafx.scene.shape.ClosePath());
    }

    private void hover(double mx) {
        double w = plot.getWidth();
        double h = plot.getHeight();
        int n = samples.size();
        if (n < 2 || mx < LEFT - 4) {
            hideHover();
            return;
        }
        int i = (int) Math.round((mx - LEFT) / (w - LEFT - RIGHT) * (n - 1));
        i = Math.max(0, Math.min(n - 1, i));
        History.Sample s = samples.get(i);
        int max = maxY();
        double xx = x(i, w);
        cross.setStartX(xx);
        cross.setEndX(xx);
        cross.setStartY(TOP);
        cross.setEndY(h - BOTTOM);
        dot.setCenterX(xx);
        dot.setCenterY(y(s.up(), max, h));
        tip.setText(Format.time(s.at()) + "\n" + s.up() + " of " + s.desired() + " running"
                + (s.problems() > 0 ? "\n" + s.problems() + " need attention" : ""));
        tip.applyCss();
        tip.autosize();
        double tx = xx + 12;
        if (tx + tip.getWidth() > w) {
            tx = xx - 12 - tip.getWidth();
        }
        tip.relocate(tx, TOP + 4);
        cross.setVisible(true);
        dot.setVisible(true);
        tip.setVisible(true);
    }

    private void hideHover() {
        cross.setVisible(false);
        dot.setVisible(false);
        tip.setVisible(false);
    }
}
