package com.containercraft.ui.components;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * A Dashboard number tile: icon and title, a large value with an optional change badge ("+2 in 5 min"),
 * a caption that explains the number, and a trend line. The value is always text, so the tile reads the
 * same without color.
 */
public final class StatTile extends VBox {

    /** How the change badge is colored; its text always says what changed. */
    public enum Tone { GOOD, BAD, NEUTRAL }

    private final Label value = new Label("-");
    private final Label caption = new Label();
    private final Label badge = new Label();
    private final Sparkline trend = new Sparkline();

    public StatTile(Lucide icon, String title) {
        LucideIcon i = new LucideIcon(icon, 15);
        i.getStyleClass().add("stat-icon");
        StackPane iconBox = new StackPane(i);
        iconBox.getStyleClass().add("stat-icon-box");
        Label t = new Label(title);
        t.getStyleClass().add("stat-title");
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        badge.getStyleClass().add("stat-badge");
        badge.setVisible(false);
        HBox head = new HBox(10, iconBox, t);
        head.setAlignment(Pos.CENTER_LEFT);
        badge.setMinWidth(Region.USE_PREF_SIZE);
        HBox valueRow = new HBox(10, value, gap, badge);       // the badge sits beside the number
        valueRow.setAlignment(Pos.CENTER_LEFT);

        value.getStyleClass().add("stat-value");
        caption.getStyleClass().add("stat-caption");
        caption.setWrapText(true);
        caption.setMinHeight(Region.USE_PREF_SIZE);
        Region push = new Region();                            // keeps the trend at the bottom, so tiles in a
        VBox.setVgrow(push, Priority.ALWAYS);                  // row line up and the line does not jump
        getChildren().addAll(head, valueRow, caption, push, trend);
        // Pointing anywhere on the tile, or touching it (touches arrive as presses and drags), shows the
        // trend value under the pointer's x position; leaving the tile hides it.
        setOnMouseMoved(e -> trend.showValueAt(trend.sceneToLocal(e.getSceneX(), e.getSceneY()).getX()));
        setOnMousePressed(e -> trend.showValueAt(trend.sceneToLocal(e.getSceneX(), e.getSceneY()).getX()));
        setOnMouseDragged(e -> trend.showValueAt(trend.sceneToLocal(e.getSceneX(), e.getSceneY()).getX()));
        setOnMouseExited(e -> trend.hideValue());
        setSpacing(6);
        getStyleClass().addAll("panel", "stat-tile");
        setMinWidth(0);
        setMinHeight(Region.USE_PREF_SIZE);
    }

    /**
     * The icon badge's pastel color: "tint-pink", "tint-blue" or "tint-mint" (app.css); violet by default.
     * Only decoration that tells the tiles apart; the title says what each one is.
     */
    public void setTint(String tintStyle) {
        getStyleClass().removeIf(c -> c.startsWith("tint-"));
        getStyleClass().add(tintStyle);
    }

    public void setValue(String text) {
        value.setText(text);
    }

    public void setCaption(String text) {
        caption.setText(text);
    }

    /** A small badge at the top right; null hides it. */
    public void setBadge(String text, Tone tone) {
        badge.getStyleClass().removeAll("badge-good", "badge-bad", "badge-neutral");
        if (text == null) {
            badge.setVisible(false);
            return;
        }
        badge.setText(text);
        badge.getStyleClass().add(switch (tone) {
            case GOOD -> "badge-good";
            case BAD -> "badge-bad";
            case NEUTRAL -> "badge-neutral";
        });
        badge.setVisible(true);
    }

    public void setTrend(List<Double> values, Double floor) {
        trend.setValues(values, floor);
    }

    /** A trend whose points show their time and text when pointed at, clicked or touched. */
    public void setTrend(List<java.time.Instant> times, List<Double> values, Double floor, List<String> labels) {
        trend.setValues(times, values, floor, labels);
    }
}
