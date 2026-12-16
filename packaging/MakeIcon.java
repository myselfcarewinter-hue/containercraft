import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Developer tool (not part of the app): renders the app icon (the Lucide shield-check on the violet
 * gradient tile of the sidebar logo) as PNGs in several sizes, with JavaFX itself.
 *
 * <pre>
 * java -cp target\containercraft-0.1.0-SNAPSHOT.jar packaging\MakeIcon.java OUTDIR
 * </pre>
 *
 * packaging/make-icon.py then packs the PNGs into packaging/containercraft.ico for the installer.
 */
public class MakeIcon extends Application {

    private static Path out;

    public static void main(String[] args) {
        out = Path.of(args.length > 0 ? args[0] : "icon-out");
        launch(args);
    }

    @Override
    public void start(Stage stage) throws Exception {
        Files.createDirectories(out);
        for (int size : new int[]{16, 24, 32, 48, 64, 128, 256}) {
            double radius = size * 0.22;
            com.containercraft.ui.components.LucideIcon icon =
                    new com.containercraft.ui.components.LucideIcon(com.containercraft.ui.components.Lucide.SHIELD_CHECK, size * 0.62);
            StackPane tile = new StackPane(icon);
            tile.setPrefSize(size, size);
            tile.setMinSize(size, size);
            tile.setMaxSize(size, size);
            tile.setStyle("-cc-icon: white; -fx-background-radius: " + radius + ";"
                    + "-fx-background-color: linear-gradient(to bottom right, #8b77ee, #5845d1);");
            StackPane root = new StackPane(tile);
            root.setStyle("-fx-background-color: transparent;");
            Scene scene = new Scene(root, size, size, Color.TRANSPARENT);
            scene.getStylesheets().add(com.containercraft.ui.ContainerCraftApp.class.getResource("app.css").toExternalForm());
            root.applyCss();
            root.layout();
            SnapshotParameters p = new SnapshotParameters();
            p.setFill(Color.TRANSPARENT);
            WritableImage img = tile.snapshot(p, null);
            save(img, out.resolve("app-icon-" + size + ".png").toFile());
        }
        Platform.exit();
    }

    private static void save(WritableImage img, File file) throws Exception {
        int w = (int) img.getWidth();
        int h = (int) img.getHeight();
        BufferedImage b = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        PixelReader r = img.getPixelReader();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                b.setRGB(x, y, r.getArgb(x, y));
            }
        }
        ImageIO.write(b, "png", file);
    }
}
