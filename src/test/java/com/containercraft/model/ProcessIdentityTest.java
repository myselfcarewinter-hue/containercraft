package com.containercraft.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProcessIdentityTest {

    @Test
    void identityOfCurrentProcessMatchesItself() {
        ProcessIdentity me = ProcessIdentity.of(ProcessHandle.current());

        // Start time is available on Linux, macOS and Windows for our own process.
        assertTrue(me.isVerifiable());
        assertTrue(me.matches(ProcessHandle.current()));
        assertTrue(me.findLive().isPresent());
    }

    @Test
    void samePidWithDifferentStartTimeIsNotAMatch() {
        // Simulates PID reuse: same number, but the saved start time belongs to an older process.
        ProcessHandle current = ProcessHandle.current();
        ProcessIdentity stale = new ProcessIdentity(current.pid(), Instant.EPOCH);

        assertFalse(stale.matches(current));
        assertTrue(stale.findLive().isEmpty());
    }

    @Test
    void unverifiableIdentityNeverMatches() {
        ProcessIdentity noStartTime = new ProcessIdentity(ProcessHandle.current().pid(), null);

        assertFalse(noStartTime.isVerifiable());
        assertFalse(noStartTime.matches(ProcessHandle.current()));
    }

    @Test
    void exitedProcessIsNotFound() throws Exception {
        Process p = new ProcessBuilder(com.containercraft.testapps.JavaCommand.of("exit", "0")).start();
        ProcessIdentity id = ProcessIdentity.of(p.toHandle());
        p.waitFor();

        assertTrue(id.findLive().isEmpty());
    }

    @Test
    void rejectsInvalidPid() {
        assertThrows(IllegalArgumentException.class, () -> new ProcessIdentity(0, null));
    }
}
