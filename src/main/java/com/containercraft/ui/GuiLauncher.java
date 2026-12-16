package com.containercraft.ui;

import javafx.application.Application;

/**
 * Starts the desktop app ({@code containercraft gui [--data DIR]}).
 *
 * <p>A separate launcher class (not the {@link javafx.application.Application} subclass itself) is
 * needed when JavaFX is loaded from the class path, as in the shaded jar: the JVM's main class must
 * not extend {@code Application}.
 */
public final class GuiLauncher {

    private GuiLauncher() {
    }

    public static int launch(String[] args) {
        Application.launch(ContainerCraftApp.class, args);
        return 0;
    }
}
