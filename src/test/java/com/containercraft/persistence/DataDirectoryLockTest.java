package com.containercraft.persistence;

import com.containercraft.control.OrchestrationService;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** GUI step 1: only one supervisor (shell or desktop app) per data folder. */
class DataDirectoryLockTest {

    private Path dir;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-lock-test");
    }

    @AfterEach
    void tearDown() throws IOException {
        TestFiles.deleteRecursively(dir);
    }

    @Test
    void aSecondHolderIsRefusedWithTheFirstHoldersPidUntilTheFirstCloses() throws IOException {
        Path data = dir.resolve("data");
        DataDirectoryLock first = DataDirectoryLock.acquire(data);
        assertTrue(Files.readString(first.file(), StandardCharsets.UTF_8)
                .startsWith("process " + ProcessHandle.current().pid() + " since "), "the holder is readable");
        DataDirectoryInUseException e = assertThrows(DataDirectoryInUseException.class, () -> DataDirectoryLock.acquire(data));
        assertTrue(e.getMessage().contains("already used by another ContainerCraft")
                && e.getMessage().contains("process " + ProcessHandle.current().pid()), e.getMessage());
        first.close();
        first.close();                                         // idempotent
        DataDirectoryLock second = DataDirectoryLock.acquire(data);
        second.close();
    }

    @Test
    void theServiceHoldsTheLockWhileOpenAndReleasesItOnClose() {
        OrchestrationService a = OrchestrationService.create(dir);
        try {
            assertThrows(DataDirectoryInUseException.class, () -> OrchestrationService.create(dir),
                    "a shell and the app must not supervise the same folder");
        } finally {
            a.close();
        }
        OrchestrationService b = OrchestrationService.create(dir);
        b.close();
    }
}
