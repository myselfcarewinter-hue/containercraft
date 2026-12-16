package com.containercraft.ui;

import atlantafx.base.controls.Notification;
import atlantafx.base.theme.Styles;
import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import com.containercraft.ui.components.Lucide;
import com.containercraft.ui.components.LucideIcon;

/**
 * Short messages in the top-right corner ("Deployed web", "Could not start: ..."). Success and info
 * messages close themselves after a few seconds; errors stay until closed, so they are never missed.
 * Each message has an icon and a word as well as a color (color is never the only signal).
 */
public final class Toasts {

    private final VBox layer = new VBox(10);

    public Toasts() {
        layer.setAlignment(Pos.TOP_RIGHT);
        layer.setPadding(new Insets(72, 20, 20, 20));
        layer.setPickOnBounds(false);                          // clicks pass through the empty area
        layer.setMaxWidth(Region.USE_PREF_SIZE);
        layer.getStyleClass().add("toast-layer");
    }

    /** The overlay to put on top of the window content. */
    public VBox layer() {
        return layer;
    }

    public void success(String text) {
        show(text, Lucide.CHECK_CIRCLE, Styles.SUCCESS, Duration.seconds(4));
    }

    public void info(String text) {
        show(text, Lucide.INFO, Styles.ACCENT, Duration.seconds(5));
    }

    public void error(String text) {
        show(text, Lucide.ALERT_CIRCLE, Styles.DANGER, null);
    }

    private void show(String text, Lucide icon, String style, Duration autoClose) {
        BackgroundJobs.onFx(() -> {
            Notification n = new Notification(text, new LucideIcon(icon));
            n.getStyleClass().addAll(style, Styles.ELEVATED_2);
            n.setPrefWidth(380);
            n.setMaxWidth(380);
            n.setMaxHeight(Region.USE_PREF_SIZE);
            n.setOnClose(e -> close(n));
            layer.getChildren().add(n);
            FadeTransition in = new FadeTransition(Duration.millis(150), n);
            in.setFromValue(0);
            in.setToValue(1);
            in.play();
            if (autoClose != null) {
                PauseTransition wait = new PauseTransition(autoClose);
                wait.setOnFinished(e -> close(n));
                wait.play();
            }
        });
    }

    private void close(Notification n) {
        FadeTransition out = new FadeTransition(Duration.millis(150), n);
        out.setToValue(0);
        out.setOnFinished(e -> layer.getChildren().remove(n));
        out.play();
    }
}
