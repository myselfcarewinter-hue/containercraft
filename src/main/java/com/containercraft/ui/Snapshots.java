package com.containercraft.ui;

import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Developer option {@code -Dcc.snapshots=DIR}: renders every page in the dark and the light theme,
 * saves each as a PNG ({@code dark-01-dashboard.png}, ...) and then calls {@code done}. Used to review
 * the design and to take screenshots for the documentation, without screen-capture tools.
 *
 * <p>Uses JavaFX's own {@link Scene#snapshot} and the JDK's ImageIO, so no extra library is needed.
 */
public final class Snapshots {

    private Snapshots() {
    }

    public static void run(Scene scene, MainWindow window, ThemeManager theme, Path dir, Runnable done) {
        boolean original = theme.darkProperty().get();         // the theme is a saved preference: put it back
        Runnable finish = () -> {
            theme.darkProperty().set(original);
            done.run();
        };
        List<Runnable> steps = new ArrayList<>();
        for (boolean dark : new boolean[]{true, false}) {
            for (Page p : Page.values()) {
                String name = (dark ? "dark" : "light") + String.format("-%02d-", p.ordinal() + 1)
                        + p.name().toLowerCase() + ".png";
                steps.add(() -> {
                    theme.darkProperty().set(dark);
                    window.select(p);
                });
                steps.add(() -> {
                    save(scene.snapshot(null), dir.resolve(name));
                    // Scrolling pages: also the whole page, below the visible part.
                    if (window.currentPageNode() instanceof javafx.scene.control.ScrollPane sp && sp.getContent() != null) {
                        javafx.scene.SnapshotParameters params = new javafx.scene.SnapshotParameters();
                        // The page area is transparent; the window background (page gradient) is on the root.
                        if (scene.getRoot() instanceof javafx.scene.layout.Region rootRegion
                                && rootRegion.getBackground() != null && !rootRegion.getBackground().getFills().isEmpty()) {
                            params.setFill(rootRegion.getBackground().getFills().get(0).getFill());
                        }
                        save(sp.getContent().snapshot(params, null), dir.resolve(name.replace(".png", "-full.png")));
                    }
                    // Incidents: the replay results live in a nested scroll area; save them whole too.
                    if (window.currentPageNode() != null
                            && window.currentPageNode().lookup(".replay-box") instanceof javafx.scene.layout.Region box
                            && box.getScene() != null) {
                        javafx.scene.SnapshotParameters params = new javafx.scene.SnapshotParameters();
                        if (scene.getRoot() instanceof javafx.scene.layout.Region rootRegion
                                && rootRegion.getBackground() != null && !rootRegion.getBackground().getFills().isEmpty()) {
                            params.setFill(rootRegion.getBackground().getFills().get(0).getFill());
                        }
                        save(box.snapshot(params, null), dir.resolve(name.replace(".png", "-replay.png")));
                    }
                    // Dashboard: point at every tile's trend line (as a mouse would) to check the values.
                    if (p == Page.DASHBOARD && window.currentPageNode() != null) {
                        var lines = window.currentPageNode().lookupAll(".sparkline");
                        for (javafx.scene.Node n : lines) {
                            if (n instanceof javafx.scene.layout.Region r) {
                                javafx.geometry.Point2D at = r.localToScene(r.getWidth() * 0.7, r.getHeight() / 2);
                                r.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_MOVED,
                                        at.getX(), at.getY(), 0, 0, javafx.scene.input.MouseButton.NONE, 0, false,
                                        false, false, false, false, false, false, true, false, false, null));
                            }
                        }
                        save(scene.snapshot(null), dir.resolve(name.replace(".png", "-hover.png")));
                        for (javafx.scene.Node n : lines) {                 // the tile handles the hover
                            n.getParent().fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_EXITED,
                                    0, 0, 0, 0, javafx.scene.input.MouseButton.NONE, 0, false, false, false, false,
                                    false, false, false, true, false, false, null));
                        }
                    }
                });
            }
        }
        // A narrow window (tablet-sized), to check the responsive layout: compact sidebar, 2 tile columns,
        // stacked dashboard columns, Workloads list above the detail.
        javafx.stage.Window w = scene.getWindow();
        double width = w.getWidth();
        double height = w.getHeight();
        for (Page p : new Page[]{Page.DASHBOARD, Page.WORKLOADS}) {
            String name = String.format("narrow-light-%02d-", p.ordinal() + 1) + p.name().toLowerCase() + ".png";
            steps.add(() -> {
                theme.darkProperty().set(false);
                w.setWidth(860);
                w.setHeight(900);
                window.select(p);
            });
            steps.add(() -> save(scene.snapshot(null), dir.resolve(name)));
        }
        steps.add(() -> {
            w.setWidth(width);
            w.setHeight(height);
        });
        next(steps, 0, finish);
    }

    /** Saves the window as it is now (after layout settles), then calls {@code done}. */
    public static void single(Scene scene, Path file, Runnable done) {
        PauseTransition wait = new PauseTransition(Duration.millis(350));
        wait.setOnFinished(e -> {
            save(scene.snapshot(null), file);
            done.run();
        });
        wait.play();
    }

    private static void next(List<Runnable> steps, int i, Runnable done) {
        if (i >= steps.size()) {
            done.run();
            return;
        }
        steps.get(i).run();
        PauseTransition wait = new PauseTransition(Duration.millis(350));   // let layout and CSS settle
        wait.setOnFinished(e -> next(steps, i + 1, done));
        wait.play();
    }

    private static void save(WritableImage img, Path file) {
        int w = (int) img.getWidth();
        int h = (int) img.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        PixelReader r = img.getPixelReader();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                out.setRGB(x, y, r.getArgb(x, y));
            }
        }
        try {
            Files.createDirectories(file.getParent());
            ImageIO.write(out, "png", file.toFile());
        } catch (IOException e) {
            System.err.println("[containercraft] could not save snapshot " + file + ": " + e.getMessage());
        }
    }
}
