package com.containercraft.ui.components;

import com.containercraft.ui.Format;
import javafx.scene.control.Label;
import javafx.scene.layout.Pane;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Polyline;

import java.time.Instant;
import java.util.List;

/**
 * A tiny trend line with a soft area under it, for the stat tiles. No axes: it shows the shape of the
 * last minutes, while the tile's number shows the value. Colors come from {@code app.css}
 * ({@code .sparkline-line}, {@code .sparkline-area}; the hover marks reuse the instances chart's
 * {@code .chart-cross}, {@code .chart-dot}, {@code .chart-tip}). With fewer than two points nothing is drawn.
 *
 * <p>{@link #showValueAt} shows the sample nearest to an x position: a dot on the line and a label with its
 * time and value; {@link #hideValue} hides it. The owner ({@link StatTile}) calls them for the mouse
 * anywhere over the tile, because a 36 px line is too small a target on its own.
 */
public final class Sparkline extends Pane {

    private static final double PAD = 3;

    private final Polyline line = new Polyline();
    private final Polygon area = new Polygon();
    private final Line cross = new Line();
    private final Circle dot = new Circle(3.5);
    private final Label tip = new Label();
    private List<Double> values = List.of();
    private List<Instant> times = List.of();
    private List<String> labels = List.of();
    private Double floor;
    private double hoverX = -1;                                // -1 = no value shown

    public Sparkline() {
        getStyleClass().add("sparkline");
        line.getStyleClass().add("sparkline-line");
        area.getStyleClass().add("sparkline-area");
        cross.getStyleClass().add("chart-cross");
        dot.getStyleClass().add("chart-dot");
        tip.getStyleClass().addAll("chart-tip", "sparkline-tip");
        for (javafx.scene.Node n : new javafx.scene.Node[]{line, area, cross, dot, tip}) {
            n.setManaged(false);
        }
        cross.setMouseTransparent(true);
        dot.setMouseTransparent(true);
        tip.setMouseTransparent(true);
        getChildren().addAll(area, line, cross, dot, tip);
        setMinHeight(32);
        setPrefHeight(36);
        widthProperty().addListener(o -> redraw());
        heightProperty().addListener(o -> redraw());
        hideValue();
    }

    /**
     * Values without times: the line only, no value on hover.
     *
     * @param values oldest first
     * @param floor  the value drawn at the bottom (e.g. 0), or null to use the smallest value
     */
    public void setValues(List<Double> values, Double floor) {
        setValues(List.of(), values, floor, List.of());
    }

    /**
     * Values with their sample times and texts; pointing at the line shows "time  text" of the nearest one.
     *
     * @param times  one per value, oldest first
     * @param labels one per value, e.g. "3 of 4 running" (lists of another size = no hover values)
     */
    public void setValues(List<Instant> times, List<Double> values, Double floor, List<String> labels) {
        this.values = List.copyOf(values);
        boolean ok = times.size() == values.size() && labels.size() == values.size();
        this.times = ok ? List.copyOf(times) : List.of();
        this.labels = ok ? List.copyOf(labels) : List.of();
        this.floor = floor;
        redraw();
    }

    private double min() {
        return floor != null ? floor : values.stream().mapToDouble(Double::doubleValue).min().orElse(0);
    }

    private double y(double v, double min, double max, double h) {
        double span = max - min;
        double k = span <= 0 ? 0.5 : (v - min) / span;                  // a flat line sits in the middle
        return PAD + (h - 2 * PAD) * (1 - k);
    }

    private void redraw() {
        line.getPoints().clear();
        area.getPoints().clear();
        double w = getWidth();
        double h = getHeight();
        int n = values.size();
        if (n < 2 || w <= 0 || h <= 0) {
            hideValue();
            return;
        }
        double min = min();
        double max = values.stream().mapToDouble(Double::doubleValue).max().orElse(0);
        for (int i = 0; i < n; i++) {
            double x = w * i / (n - 1);
            double y = y(values.get(i), min, max, h);
            line.getPoints().addAll(x, y);
            area.getPoints().addAll(x, y);
        }
        area.getPoints().addAll(w, h, 0.0, h);
        if (hoverX >= 0) {
            showValueAt(hoverX);                               // new data every 2 s: keep the value shown
        }
    }

    /** Shows the sample nearest to {@code mx} (x in this line's own coordinates; clamped to its width). */
    public void showValueAt(double mx) {
        double w = getWidth();
        double h = getHeight();
        int n = values.size();
        if (n < 2 || w <= 0 || times.isEmpty()) {
            hideValue();
            return;
        }
        hoverX = mx;
        int i = (int) Math.round(Math.max(0, Math.min(w, mx)) / w * (n - 1));
        double max = values.stream().mapToDouble(Double::doubleValue).max().orElse(0);
        double x = w * i / (n - 1);
        double y = y(values.get(i), min(), max, h);
        cross.setStartX(x);
        cross.setEndX(x);
        cross.setStartY(0);
        cross.setEndY(h);
        dot.setCenterX(x);
        dot.setCenterY(y);
        tip.setText(Format.time(times.get(i)) + "  " + labels.get(i));
        tip.applyCss();
        tip.autosize();
        double tx = x + 10;
        if (tx + tip.getWidth() > w) {
            tx = Math.max(0, x - 10 - tip.getWidth());
        }
        tip.relocate(tx, -tip.getHeight() - 4);                // above the line, over the caption
        cross.setVisible(true);
        dot.setVisible(true);
        tip.setVisible(true);
        toFront();
    }

    public void hideValue() {
        hoverX = -1;
        cross.setVisible(false);
        dot.setVisible(false);
        tip.setVisible(false);
    }
}
