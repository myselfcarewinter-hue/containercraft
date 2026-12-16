package com.containercraft.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GUI step 5: where the installed app and the project-run app keep their data and find the samples. */
class AppPathsTest {

    @TempDir
    Path tmp;

    @Test
    void dataFolderIsCcDataFromTheProjectAndTheHomeFolderWhenInstalled() {
        Path home = tmp.resolve("home");
        assertEquals(Path.of("cc-data"), AppPaths.defaultDataDir(Optional.empty(), home));
        assertEquals(home.resolve("ContainerCraft").resolve("data"),
                AppPaths.defaultDataDir(Optional.of(tmp.resolve("install").resolve("ContainerCraft.exe")), home));
    }

    @Test
    void theInstalledAppRemembersItsOwnLastFolder() {
        assertEquals("lastDataDir", AppPaths.lastDirKey(false), "unchanged for the project-run app");
        assertEquals("installed.lastDataDir", AppPaths.lastDirKey(true));
    }

    @Test
    void samplesAreFoundInTheProjectOrNextToTheInstalledJar() throws IOException {
        Path project = tmp.resolve("project");
        Files.createDirectories(project.resolve("samples"));
        assertEquals(Optional.of(project.resolve("samples").toAbsolutePath()), AppPaths.samplesDir(Optional.empty(), project));

        Path install = tmp.resolve("install");
        Path launcher = install.resolve("ContainerCraft.exe");
        assertTrue(AppPaths.samplesDir(Optional.of(launcher), project).isEmpty(), "installed: not the current folder");
        Files.createDirectories(install.resolve("app").resolve("samples"));
        assertEquals(Optional.of(install.resolve("app").resolve("samples").toAbsolutePath()),
                AppPaths.samplesDir(Optional.of(launcher), project));
        assertTrue(AppPaths.samplesDir(Optional.empty(), tmp.resolve("nowhere")).isEmpty());
    }
}
