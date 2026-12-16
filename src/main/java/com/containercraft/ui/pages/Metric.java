package com.containercraft.ui.pages;

import com.containercraft.ui.components.ResponsiveColumns;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;

/** A small number box (value above, label below) and a row of them that wraps on narrow panes. */
final class Metric {

    private Metric() {
    }

    static VBox of(Label value, String name) {
        value.getStyleClass().add("metric-value");
        Label l = new Label(name);
        l.getStyleClass().add("metric-label");
        VBox box = new VBox(2, value, l);
        box.getStyleClass().add("metric");
        javafx.scene.layout.HBox.setHgrow(box, Priority.ALWAYS);
        box.setMaxWidth(Double.MAX_VALUE);
        box.setMinWidth(0);
        return box;
    }

    static VBox of(String value, String name) {
        return of(new Label(value), name);
    }

    /** Five (or fewer) numbers in one row when there is room, three per row otherwise. */
    static Node row(List<? extends Node> metrics) {
        int n = metrics.size();
        double[] all = new double[n];
        java.util.Arrays.fill(all, 100.0 / n);
        return new ResponsiveColumns(10, metrics, List.of(
                new ResponsiveColumns.Breakpoint(620, all),
                new ResponsiveColumns.Breakpoint(300, 33.3, 33.3, 33.4)));
    }
}
