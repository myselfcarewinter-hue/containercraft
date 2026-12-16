package com.containercraft.ui.components;

import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.layout.HBox;
import javafx.scene.text.Text;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * "Signal type": a word that switches on like a neon sign. When the window first shows it, each
 * letter flickers on at its own moment; afterwards, now and then, one letter blinks briefly, like an
 * old tube. Colors and the glow come from {@code app.css} ({@code .neon}, {@code .neon-letter}), so
 * the dark theme gets light letters with a stronger glow.
 *
 * <p>With {@link #animatedProperty()} false (Settings, "Reduce motion") every letter is simply on.
 * Timelines run only while the window is showing.
 */
public final class SignalType extends HBox {

    private static final Interpolator STEP = Interpolator.DISCRETE;

    private final List<Text> letters = new ArrayList<>();
    private final BooleanProperty animated = new SimpleBooleanProperty(true);
    private final Random random = new Random();
    private Timeline intro;
    private Timeline blink;
    private PauseTransition idle;
    private boolean introDone;

    public SignalType(String word) {
        getStyleClass().add("neon");
        setAlignment(Pos.CENTER_LEFT);
        for (char c : word.toCharArray()) {
            Text t = new Text(String.valueOf(c));
            t.getStyleClass().add("neon-letter");
            letters.add(t);
            getChildren().add(t);
        }
        setAccessibleRole(AccessibleRole.TEXT);
        setAccessibleText(word);
        animated.addListener((o, a, b) -> update());
        sceneProperty().addListener((o, a, scene) -> {
            if (scene != null) {
                scene.windowProperty().addListener((o2, w0, w) -> {
                    if (w != null) {
                        w.showingProperty().addListener((o3, s0, s) -> update());
                    }
                    update();
                });
            }
            update();
        });
    }

    /** False: all letters steadily on, no flicker (Settings, "Reduce motion"). */
    public BooleanProperty animatedProperty() {
        return animated;
    }

    private boolean showing() {
        return getScene() != null && getScene().getWindow() != null && getScene().getWindow().isShowing();
    }

    private void update() {
        stop();
        if (!animated.get() || !showing()) {
            letters.forEach(t -> t.setOpacity(1));
            return;
        }
        if (introDone) {
            scheduleBlink();
        } else {
            playIntro();
        }
    }

    private void stop() {
        if (intro != null) {
            intro.stop();
        }
        if (blink != null) {
            blink.stop();
        }
        if (idle != null) {
            idle.stop();
        }
    }

    /** Every letter starts dark and flickers on 2 to 4 times, at its own random moment. */
    private void playIntro() {
        intro = new Timeline();
        for (Text t : letters) {
            t.setOpacity(0.12);
            double at = 150 + random.nextInt(900);
            int flickers = 1 + random.nextInt(3);
            for (int i = 0; i < flickers; i++) {
                intro.getKeyFrames().add(frame(t, at, 1.0));
                at += 40 + random.nextInt(90);
                intro.getKeyFrames().add(frame(t, at, 0.2 + random.nextDouble() * 0.25));
                at += 40 + random.nextInt(110);
            }
            intro.getKeyFrames().add(frame(t, at, 1.0));
        }
        intro.setOnFinished(e -> {
            introDone = true;
            scheduleBlink();
        });
        intro.play();
    }

    /** After a quiet 4 to 10 seconds, one letter blinks twice, then the next pause starts. */
    private void scheduleBlink() {
        idle = new PauseTransition(Duration.seconds(4 + random.nextDouble() * 6));
        idle.setOnFinished(e -> {
            Text t = letters.get(random.nextInt(letters.size()));
            blink = new Timeline(frame(t, 0, 0.35), frame(t, 70, 1.0), frame(t, 140, 0.5), frame(t, 200, 1.0));
            blink.setOnFinished(e2 -> scheduleBlink());
            blink.play();
        });
        idle.play();
    }

    private static KeyFrame frame(Text t, double millis, double opacity) {
        return new KeyFrame(Duration.millis(millis), new KeyValue(t.opacityProperty(), opacity, STEP));
    }
}
