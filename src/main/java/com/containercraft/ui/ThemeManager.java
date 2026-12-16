package com.containercraft.ui;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import javafx.application.Application;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;

import java.util.prefs.Preferences;

/**
 * Light and dark appearance (AtlantaFX Primer themes). Dark is the default; the choice is remembered
 * for the user (Java preferences, not the data folder, because it belongs to the person, not to the
 * supervised workloads). The app's own stylesheet uses the theme's color variables, so it follows.
 */
public final class ThemeManager {

    private static final String KEY = "darkTheme";
    private static final String MOTION_KEY = "reduceMotion";

    private final Preferences prefs = Preferences.userNodeForPackage(ThemeManager.class);
    private final BooleanProperty dark = new SimpleBooleanProperty(prefs.getBoolean(KEY, true));
    private final BooleanProperty reduceMotion = new SimpleBooleanProperty(prefs.getBoolean(MOTION_KEY, false));
    private static final String NAME_KEY = "userName";
    /** The person's name for the Dashboard greeting ("Good evening, Katir"); editable in Settings. */
    private final javafx.beans.property.StringProperty userName =
            new javafx.beans.property.SimpleStringProperty(prefs.get(NAME_KEY, "Katir"));

    public ThemeManager() {
        dark.addListener((obs, was, now) -> {
            apply();
            prefs.putBoolean(KEY, now);
        });
        reduceMotion.addListener((obs, was, now) -> prefs.putBoolean(MOTION_KEY, now));
        userName.addListener((obs, was, now) -> prefs.put(NAME_KEY, now == null ? "" : now.strip()));
    }

    public javafx.beans.property.StringProperty userNameProperty() {
        return userName;
    }

    /** Applies the current theme to the whole application. */
    public void apply() {
        Application.setUserAgentStylesheet(dark.get() ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet());
    }

    public BooleanProperty darkProperty() {
        return dark;
    }

    /**
     * The style class that selects the app's color tokens in {@code app.css}: "theme-dark" or
     * "theme-light". It goes on the scene root (MainWindow) and on dialog panes (Dialogs).
     */
    public String styleClass() {
        return dark.get() ? "theme-dark" : "theme-light";
    }

    /** Keeps {@link #styleClass()} on {@code node} while the theme changes. */
    public void track(javafx.scene.Parent node) {
        Runnable set = () -> {
            node.getStyleClass().removeAll("theme-dark", "theme-light");
            node.getStyleClass().add(styleClass());
        };
        dark.addListener((obs, was, now) -> set.run());
        set.run();
    }

    /** True: decorative animations (the dotted waves) show a still frame. Remembered like the theme. */
    public BooleanProperty reduceMotionProperty() {
        return reduceMotion;
    }

    public void toggle() {
        dark.set(!dark.get());
    }
}
