package com.containercraft.ui.components;

import atlantafx.base.theme.Styles;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * A friendly "nothing here yet" panel: a large icon, a title, one or two sentences that say what to do
 * next, optional feature chips and optional action buttons. Every empty screen uses it, so an empty
 * screen always explains itself instead of showing a blank area.
 */
public final class EmptyState extends StackPane {

    public EmptyState(Lucide icon, String title, String text, List<String> chips, Node... actions) {
        LucideIcon big = new LucideIcon(icon, 36);
        big.getStyleClass().add("empty-state-icon");
        StackPane badge = new StackPane(big);
        badge.getStyleClass().add("empty-state-badge");

        Label t = new Label(title);
        t.getStyleClass().add(Styles.TITLE_3);
        Label d = new Label(text);
        d.getStyleClass().add(Styles.TEXT_MUTED);
        d.setWrapText(true);
        d.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        d.setMaxWidth(520);
        d.setAlignment(Pos.CENTER);
        d.setStyle("-fx-text-alignment: center;");

        VBox box = new VBox(14, badge, t, d);
        box.setAlignment(Pos.CENTER);
        box.setMaxWidth(560);
        if (!chips.isEmpty()) {
            FlowPane flow = new FlowPane(8, 8);
            flow.setAlignment(Pos.CENTER);
            flow.setMaxWidth(560);
            for (String c : chips) {
                Label chip = new Label(c);
                chip.getStyleClass().add("chip");
                flow.getChildren().add(chip);
            }
            box.getChildren().add(flow);
        }
        if (actions.length > 0) {
            javafx.scene.layout.HBox row = new javafx.scene.layout.HBox(10, actions);
            row.setAlignment(Pos.CENTER);
            box.getChildren().add(row);
        }
        getChildren().add(box);
        getStyleClass().add("empty-state");
    }
}
