package com.containercraft.ui.components;

import com.containercraft.ui.Format;
import com.containercraft.ui.model.EventText;
import com.containercraft.ui.model.IncidentView;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;

import java.time.Instant;
import java.util.List;

/**
 * An incident on one line: from its start (left) to its end or "now" (right), a marker for every
 * failure (red), give-up into a crash loop (dark red, larger), restart (violet) and recovery (green).
 * Markers have a ring in the card color so close ones stay apart; hover one for its time and what
 * happened. A legend below names the four marker kinds (identity is never color alone: the legend and
 * tooltips say it in words).
 */
public final class IncidentStrip extends VBox {

    private static final double HEIGHT = 44;
    private static final double R = 6;

    private final Pane lane = new Pane();
    private final Label from = new Label();
    private final Label to = new Label();
    private List<IncidentView.Marker> markers = List.of();

    public IncidentStrip() {
        getStyleClass().add("incident-strip");
        lane.setMinHeight(HEIGHT);
        lane.setPrefHeight(HEIGHT);
        lane.widthProperty().addListener((o, a, b) -> layoutMarkers());
        from.getStyleClass().add("chart-tick");
        to.getStyleClass().add("chart-tick");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox axis = new HBox(from, gap, to);
        HBox legend = new HBox(16, legend("strip-failure", "Failure"), legend("strip-gaveup", "Gave up (crash loop)"),
                legend("strip-restart", "Restart"), legend("strip-recovered", "Recovered"));
        legend.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(lane, axis, legend);
        setSpacing(4);
    }

    private static Label legend(String style, String text) {
        Circle c = new Circle(5);
        c.getStyleClass().addAll("strip-marker", style);
        Label l = new Label(text, c);
        l.getStyleClass().add("legend-label");
        return l;
    }

    /** @param end the incident's end, or the time it was observed until while open */
    public void show(Instant start, Instant end, boolean open, List<IncidentView.Marker> markers) {
        this.markers = markers;
        from.setText("Started " + Format.time(start));
        to.setText((open ? "Still open at " : "Ended ") + Format.time(end));
        layoutMarkers();
    }

    private void layoutMarkers() {
        lane.getChildren().clear();
        double w = lane.getWidth();
        if (w <= 0) {
            return;
        }
        double y = HEIGHT / 2;
        Line base = new Line(R, y, w - R, y);
        base.getStyleClass().add("strip-base");
        lane.getChildren().add(base);
        // Restarts last and smaller: a restart is often followed by its recovery within a second, and a
        // small dot on top keeps both visible.
        List<IncidentView.Marker> ordered = new java.util.ArrayList<>(markers);
        ordered.sort(java.util.Comparator.comparing(m -> m.type() == IncidentView.MarkerType.RESTART));
        for (IncidentView.Marker m : ordered) {
            double x = R + m.position() * (w - 2 * R);
            double r = switch (m.type()) {
                case GAVE_UP -> R + 1.5;
                case RESTART -> R - 2;
                default -> R;
            };
            // Restarts sit in their own lane just above the line, so a recovery right after stays visible.
            Circle c = new Circle(x, m.type() == IncidentView.MarkerType.RESTART ? y - 13 : y, r);
            c.getStyleClass().addAll("strip-marker", switch (m.type()) {
                case FAILURE -> "strip-failure";
                case GAVE_UP -> "strip-gaveup";
                case RESTART -> "strip-restart";
                case RECOVERED -> "strip-recovered";
            });
            Tooltip.install(c, new Tooltip(Format.time(m.event().at()) + "  " + EventText.title(m.event())
                    + (EventText.detail(m.event()).isEmpty() ? "" : "\n" + EventText.detail(m.event()))));
            lane.getChildren().add(c);
        }
    }
}
