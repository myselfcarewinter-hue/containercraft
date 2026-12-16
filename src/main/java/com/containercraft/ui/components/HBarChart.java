package com.containercraft.ui.components;

import com.containercraft.ui.model.PolicyCharts;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * A horizontal bar chart: one row per strategy with its name, a bar and the exact value as text (the
 * value never depends on color). The best value of the chart is the accent color, the others a
 * quiet tint; the current strategy carries a small "current" tag. One series per chart, so no legend:
 * the title names the metric. Hover a row for the full strategy and value.
 */
public final class HBarChart extends VBox {

    private static final double LABEL_WIDTH = 250;

    public HBarChart() {
        setSpacing(8);
        getStyleClass().add("hbar-chart");
        setMinHeight(Region.USE_PREF_SIZE);
    }

    public void setBars(List<PolicyCharts.Bar> bars) {
        getChildren().clear();
        double max = bars.stream().mapToDouble(PolicyCharts.Bar::value).max().orElse(0);
        for (PolicyCharts.Bar b : bars) {
            Label name = new Label(b.strategy());
            name.getStyleClass().addAll("hbar-name", "mono");
            name.setMinWidth(0);
            name.setMaxWidth(Double.MAX_VALUE);
            HBox nameBox = new HBox(6, name);
            nameBox.setAlignment(Pos.CENTER_LEFT);
            if (b.current()) {
                Label tag = new Label("current");
                tag.getStyleClass().add("hbar-tag");
                tag.setMinWidth(Region.USE_PREF_SIZE);
                nameBox.getChildren().add(tag);
            }
            nameBox.setPrefWidth(LABEL_WIDTH);
            nameBox.setMinWidth(LABEL_WIDTH);
            nameBox.setMaxWidth(LABEL_WIDTH);

            Region fill = new Region();
            fill.getStyleClass().addAll("hbar-fill", b.best() ? "hbar-best" : "hbar-other");
            fill.setMaxWidth(Region.USE_PREF_SIZE);
            StackPane track = new StackPane(fill);
            track.getStyleClass().add("hbar-track");
            StackPane.setAlignment(fill, Pos.CENTER_LEFT);
            HBox.setHgrow(track, Priority.ALWAYS);
            double fraction = max <= 0 || !b.applicable() ? 0 : b.value() / max;
            track.widthProperty().addListener((o, a, w) -> fill.setPrefWidth(Math.max(fraction > 0 ? 4 : 0, w.doubleValue() * fraction)));

            Label value = new Label(b.text());
            value.getStyleClass().add(b.best() ? "hbar-value-best" : "hbar-value");
            value.setMinWidth(64);
            value.setAlignment(Pos.CENTER_RIGHT);

            HBox row = new HBox(10, nameBox, track, value);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("hbar-row");
            Tooltip.install(row, new Tooltip(b.strategy() + ": " + b.text()
                    + (b.best() ? " (best here)" : "") + (b.current() ? " (current)" : "")
                    + (b.applicable() ? "" : "\nNot applicable: no failure episode was decided for this strategy.")));
            getChildren().add(row);
        }
    }
}
