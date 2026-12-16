package com.containercraft.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Where the desktop app keeps things, depending on how it was started:
 *
 * <ul>
 *   <li><b>From the project</b> ({@code java -jar target\...jar gui}): the data folder defaults to
 *       {@code cc-data} in the current folder (the shell's default) and the examples use the project's
 *       {@code samples} folder.</li>
 *   <li><b>Installed</b> (the {@code .msi} / app image made by jpackage, which sets the system property
 *       {@code jpackage.app-path} to the launcher's path): the install folder is read-only, so data goes
 *       to {@code %USERPROFILE%\ContainerCraft\data}, and the examples use the {@code samples} copied
 *       next to the jar ({@code <install>\app\samples}).</li>
 * </ul>
 *
 * The decisions are pure functions of their inputs, so they are unit-tested.
 */
public final class AppPaths {

    private AppPaths() {
    }

    /** The launcher's path if this is the installed app, else empty. */
    public static Optional<Path> appLauncher() {
        return Optional.ofNullable(System.getProperty("jpackage.app-path")).map(Path::of);
    }

    public static Path defaultDataDir() {
        return defaultDataDir(appLauncher(), Path.of(System.getProperty("user.home")));
    }

    static Path defaultDataDir(Optional<Path> launcher, Path userHome) {
        return launcher.isPresent() ? userHome.resolve("ContainerCraft").resolve("data") : Path.of("cc-data");
    }

    /**
     * Preference key of "the data folder used last time": separate for the installed app, so it never
     * opens a folder the project-run app used (both apps share the user's Java preferences).
     */
    static String lastDirKey(boolean installed) {
        return installed ? "installed.lastDataDir" : "lastDataDir";
    }

    /** The folder with ticker.py, flaky.py and Hello.java, if there is one. */
    public static Optional<Path> samplesDir() {
        return samplesDir(appLauncher(), Path.of("").toAbsolutePath());
    }

    static Optional<Path> samplesDir(Optional<Path> launcher, Path currentDir) {
        Path dir = launcher.map(l -> l.toAbsolutePath().getParent().resolve("app").resolve("samples"))
                .orElse(currentDir.resolve("samples"));
        return Files.isDirectory(dir) ? Optional.of(dir.toAbsolutePath()) : Optional.empty();
    }
}
