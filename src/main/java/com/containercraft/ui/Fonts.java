package com.containercraft.ui;

import javafx.scene.text.Font;

import java.io.IOException;
import java.io.InputStream;

/**
 * The bundled headline font, Plus Jakarta Sans (SIL Open Font License, see
 * {@code ui/fonts/PLUS-JAKARTA-SANS-OFL.txt}). Only the Bold and ExtraBold styles are bundled: the app
 * uses it for bold text (titles, numbers, names); ordinary text stays in the system font.
 *
 * <p>In CSS: {@code -fx-font-family: "Plus Jakarta Sans"; -fx-font-weight: bold;} for bold, and the
 * family "Plus Jakarta Sans ExtraBold" (registered as its own family) for the biggest headlines.
 */
public final class Fonts {

    public static final String BOLD_FAMILY = "Plus Jakarta Sans";
    public static final String EXTRA_BOLD_FAMILY = "Plus Jakarta Sans ExtraBold";

    private Fonts() {
    }

    /** Registers the bundled fonts with JavaFX; call once before the first scene is shown. */
    public static void load() {
        for (String file : new String[]{"PlusJakartaSans-Bold.ttf", "PlusJakartaSans-ExtraBold.ttf"}) {
            try (InputStream in = Fonts.class.getResourceAsStream("fonts/" + file)) {
                if (in == null || Font.loadFont(in, 14) == null) {
                    System.err.println("[containercraft] font " + file + " could not be loaded; using the system font");
                }
            } catch (IOException e) {
                System.err.println("[containercraft] font " + file + ": " + e.getMessage());
            }
        }
    }

    /** The ExtraBold headline font at {@code size} (falls back to the system font if not loaded). */
    public static Font headline(double size) {
        return Font.font(EXTRA_BOLD_FAMILY, size);
    }
}
