package com.containercraft.ui.components;

import javafx.animation.AnimationTimer;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.AccessibleRole;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Paint;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.transform.Scale;

/**
 * "Mesh lettering": a headline that looks cut from silk. It ripples in a slow breeze and billows
 * where the mouse touches it (stronger on a click).
 *
 * <p>How: the text is rendered once into three images (silk gradient, white, black). Every frame the
 * silk image is drawn in 2 px vertical strips, each moved up or down by a sum of slow sine waves (plus
 * a local "billow" around the mouse). Where the cloth slopes one way a little white is laid over the
 * strip (light catching a fold), the other way a little black (shadow), which gives the silk look.
 *
 * <p>Colors come from three hidden probe regions styled in {@code app.css} ({@code .silk-a/b/c}), so the
 * dark theme gets light silk. The animation runs at most 30 frames per second and only while the window
 * is showing; with {@link #animatedProperty()} false (Settings, "Reduce motion") one still frame is drawn.
 */
public final class MeshLettering extends Region {

    private static final double STRIP = 2;
    private static final double WAVE = 4.5;            // breeze amplitude, px
    private static final double BILLOW = 7;            // extra amplitude at the mouse, px
    private static final double PAD = 4;
    private static final long FRAME_NANOS = 33_000_000L;

    private final String text;
    private final Font font;
    private final Canvas canvas = new Canvas();
    private final Region[] probes = {probe("silk-a"), probe("silk-b"), probe("silk-c")};
    private final BooleanProperty animated = new SimpleBooleanProperty(true);
    private Image silk;
    private Image light;
    private Image dark;
    private double scale = 1;
    private double textW;
    private double textH;
    private double t;
    private long last;
    private double mouseX = -1000;
    private double billow;
    private double billowTarget;

    private final AnimationTimer timer = new AnimationTimer() {
        @Override
        public void handle(long now) {
            if (now - last < FRAME_NANOS) {
                return;
            }
            t += last == 0 ? 0 : (now - last) / 1e9;
            last = now;
            billow += (billowTarget - billow) * 0.08;
            draw();
        }
    };

    public MeshLettering(String text, Font font) {
        this.text = text;
        this.font = font;
        getStyleClass().add("mesh-lettering");
        canvas.setManaged(false);
        getChildren().addAll(probes);
        getChildren().add(canvas);
        setAccessibleRole(AccessibleRole.TEXT);
        setAccessibleText(text);

        for (Region p : probes) {
            p.backgroundProperty().addListener((o, a, b) -> render());   // theme changed
        }
        animated.addListener((o, a, b) -> update());
        sceneProperty().addListener((o, a, scene) -> {
            if (scene != null) {
                scene.windowProperty().addListener((o2, w0, w) -> {
                    if (w != null) {
                        w.showingProperty().addListener((o3, s0, s) -> update());
                    }
                    render();
                    update();
                });
            }
            update();
        });

        setOnMouseMoved(e -> {
            mouseX = e.getX() - PAD;
            billowTarget = 1;
        });
        setOnMouseExited(e -> billowTarget = 0);
        setOnMousePressed(e -> billow = 1.8);              // a touch makes it billow more
        render();
    }

    private static Region probe(String style) {
        Region r = new Region();
        r.getStyleClass().add(style);
        r.setManaged(false);
        r.setVisible(false);
        return r;
    }

    /** False draws one still frame instead of animating (Settings, "Reduce motion"). */
    public BooleanProperty animatedProperty() {
        return animated;
    }

    private boolean showing() {
        return getScene() != null && getScene().getWindow() != null && getScene().getWindow().isShowing();
    }

    private void update() {
        if (animated.get() && showing()) {
            last = 0;
            timer.start();
        } else {
            timer.stop();
            billow = 0;
            billowTarget = 0;
            draw();
        }
    }

    // ------------------------------------------------------------------ images

    /** Renders the three text images at the screen's scale (sharp on high-DPI screens). */
    private void render() {
        if (getScene() != null && getScene().getWindow() != null) {
            scale = Math.max(1, getScene().getWindow().getOutputScaleX());
        }
        Text node = new Text(text);
        node.setFont(font);
        textW = Math.ceil(node.getLayoutBounds().getWidth());
        textH = Math.ceil(node.getLayoutBounds().getHeight());
        SnapshotParameters params = new SnapshotParameters();
        params.setFill(Color.TRANSPARENT);
        params.setTransform(new Scale(scale, scale));

        node.setFill(new LinearGradient(0, 0, 1, 0.35, true, CycleMethod.NO_CYCLE,
                new Stop(0, color(0, Color.web("#4b3bc4"))),
                new Stop(0.55, color(1, Color.web("#9c4fd6"))),
                new Stop(1, color(2, Color.web("#d0569a")))));
        silk = node.snapshot(params, null);
        node.setFill(Color.WHITE);
        light = node.snapshot(params, null);
        node.setFill(Color.BLACK);
        dark = node.snapshot(params, null);
        requestLayout();
        draw();
    }

    private Color color(int i, Color fallback) {
        var bg = probes[i].getBackground();
        if (bg != null && !bg.getFills().isEmpty()) {
            Paint p = bg.getFills().get(0).getFill();
            if (p instanceof Color c) {
                return c;
            }
        }
        return fallback;
    }

    // ------------------------------------------------------------------ layout and drawing

    @Override
    protected double computePrefWidth(double height) {
        return textW + 2 * PAD;
    }

    @Override
    protected double computePrefHeight(double width) {
        return textH + 2 * (WAVE + BILLOW + PAD);
    }

    @Override
    protected double computeMinWidth(double height) {
        return 0;
    }

    @Override
    protected double computeMinHeight(double width) {
        return computePrefHeight(width);
    }

    @Override
    protected void layoutChildren() {
        if (canvas.getWidth() != getWidth() || canvas.getHeight() != getHeight()) {
            canvas.setWidth(getWidth());
            canvas.setHeight(getHeight());
            draw();
        }
    }

    /** Vertical offset of the cloth at x: two slow waves, plus a billow around the mouse. */
    private double offset(double x) {
        double breeze = WAVE * Math.sin(x * 0.034 - t * 1.3) * (0.65 + 0.35 * Math.sin(x * 0.011 + t * 0.45));
        double d = (x - mouseX) / 85;
        double touch = billow * BILLOW * Math.exp(-d * d) * Math.sin(x * 0.085 - t * 5.2);
        return breeze + touch;
    }

    private void draw() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        if (silk == null || textW <= 0) {
            return;
        }
        double top = (getHeight() - textH) / 2;
        for (double x = 0; x < textW; x += STRIP) {
            double w = Math.min(STRIP, textW - x);
            double dy = offset(x);
            double slope = (offset(x + STRIP) - dy) / STRIP;          // about -0.5 .. 0.5
            double sx = x * scale;
            double sw = w * scale;
            double sh = textH * scale;
            g.setGlobalAlpha(1);
            g.drawImage(silk, sx, 0, sw, sh, PAD + x, top + dy, w + 0.5, textH);
            if (slope < 0) {                                          // facing the light: a sheen
                g.setGlobalAlpha(Math.min(0.55, -slope * 1.6));
                g.drawImage(light, sx, 0, sw, sh, PAD + x, top + dy, w + 0.5, textH);
            } else if (slope > 0) {                                   // turned away: a soft shadow
                g.setGlobalAlpha(Math.min(0.35, slope * 1.1));
                g.drawImage(dark, sx, 0, sw, sh, PAD + x, top + dy, w + 0.5, textH);
            }
        }
        g.setGlobalAlpha(1);
    }
}
