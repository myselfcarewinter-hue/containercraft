package com.containercraft.ui.components;

import javafx.animation.AnimationTimer;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Background;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;

/**
 * A decorative grid of dots rising and falling in rolling waves (the "Dotted Waves" look), drawn on a
 * canvas behind other content. Purely decoration: it carries no data.
 *
 * <p>Colors follow the theme: two invisible probe regions are styled in {@code app.css} with the
 * theme's accent and muted colors, and the canvas reads them, so the waves change with the theme.
 *
 * <p>Cost: the animation runs at most 30 frames per second, only while the component is in a showing
 * window. With {@link #animatedProperty()} false (Settings, "Reduce motion") a single still frame is drawn.
 */
public final class DottedWaves extends Region {

    private static final double SPACING = 16;
    private static final long FRAME_NANOS = 33_000_000L;       // ~30 fps

    private final Canvas canvas = new Canvas();
    private final Region accentProbe = probe("waves-accent");
    private final Region baseProbe = probe("waves-base");
    private final BooleanProperty animated = new SimpleBooleanProperty(true);
    private double t;
    private long last;

    private final AnimationTimer timer = new AnimationTimer() {
        @Override
        public void handle(long now) {
            if (now - last < FRAME_NANOS) {
                return;
            }
            t += last == 0 ? 0 : (now - last) / 1e9;
            last = now;
            draw();
        }
    };

    public DottedWaves() {
        getStyleClass().add("dotted-waves");
        canvas.setManaged(false);
        getChildren().addAll(accentProbe, baseProbe, canvas);
        setMouseTransparent(true);
        sceneProperty().addListener((o, a, b) -> update());
        animated.addListener((o, a, b) -> update());
        accentProbe.backgroundProperty().addListener((o, a, b) -> draw());   // theme changed
        // Window shown/hidden: re-check when the scene gets a window.
        sceneProperty().addListener((o, a, scene) -> {
            if (scene != null) {
                scene.windowProperty().addListener((o2, w0, w) -> {
                    if (w != null) {
                        w.showingProperty().addListener((o3, s0, s) -> update());
                    }
                    update();
                });
            }
        });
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
            draw();
        }
    }

    @Override
    protected void layoutChildren() {
        double w = getWidth();
        double h = getHeight();
        if (canvas.getWidth() != w || canvas.getHeight() != h) {
            canvas.setWidth(w);
            canvas.setHeight(h);
            draw();
        }
    }

    private static Color color(Region probe, Color fallback) {
        Background bg = probe.getBackground();
        if (bg != null && !bg.getFills().isEmpty()) {
            Paint p = bg.getFills().get(0).getFill();
            if (p instanceof Color c) {
                return c;
            }
        }
        return fallback;
    }

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        if (w <= 0 || h <= 0) {
            return;
        }
        Color accent = color(accentProbe, Color.web("#58a6ff"));
        Color base = color(baseProbe, Color.GRAY);
        int cols = (int) (w / SPACING) + 2;
        int rows = (int) (h / SPACING) + 2;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                double x = c * SPACING;
                double y0 = r * SPACING;
                // Two travelling waves: one along x, a slower diagonal one; their sum in -2..2.
                double wave = Math.sin(c * 0.32 - t * 1.6 + r * 0.12) + Math.sin((c + r) * 0.18 - t * 0.9);
                double k = (wave + 2) / 4;                       // 0..1: how "high" this dot is
                double y = y0 + (k - 0.5) * 6;
                // Dots fade towards the left so text on top stays readable.
                double fade = Math.min(1, Math.max(0, (x / w - 0.25) / 0.6));
                double size = 1.2 + k * 2.2;
                g.setFill(base.interpolate(accent, k).deriveColor(0, 1, 1, (0.16 + 0.70 * k) * fade));
                g.fillOval(x - size / 2, y - size / 2, size, size);
            }
        }
    }
}
