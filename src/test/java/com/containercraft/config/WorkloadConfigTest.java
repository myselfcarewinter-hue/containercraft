package com.containercraft.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkloadConfigTest {

    @Test
    void buildsValidConfigWithDefaults() {
        WorkloadConfig c = WorkloadConfig.builder("payment-service").command("java", "-jar", "pay.jar").build();

        assertEquals("payment-service", c.name());
        assertEquals(List.of("java", "-jar", "pay.jar"), c.command());
        assertEquals(1, c.desiredInstances());
        assertEquals(ResourceConfig.DEFAULT, c.resources());
        assertEquals("always", c.restartStrategy());
        assertEquals(WorkloadConfig.DEFAULT_STOP_GRACE, c.stopGracePeriod());
        assertTrue(c.workingDirectory().isEmpty());
    }

    @Test
    void reportsAllErrorsAtOnce() {
        ConfigValidationException e = assertThrows(ConfigValidationException.class, () ->
                WorkloadConfig.builder("Bad Name!").desiredInstances(-1).build());

        // name, empty command and negative instances -> three separate messages
        assertEquals(3, e.errors().size(), e.errors().toString());
    }

    @Test
    void rejectsNullName() {
        assertThrows(ConfigValidationException.class, () ->
                WorkloadConfig.builder(null).command("x").build());
    }

    @Test
    void rejectsBlankCommandPart() {
        assertThrows(ConfigValidationException.class, () ->
                WorkloadConfig.builder("svc").command("java", " ").build());
    }

    @Test
    void rejectsNegativeGracePeriod() {
        assertThrows(ConfigValidationException.class, () ->
                WorkloadConfig.builder("svc").command("x").stopGracePeriod(Duration.ofSeconds(-1)).build());
    }

    @Test
    void configIsImmutable() {
        List<String> cmd = new ArrayList<>(List.of("python3", "app.py"));
        WorkloadConfig c = WorkloadConfig.builder("svc").command(cmd).env("A", "1").build();

        cmd.add("--evil");                      // mutating the caller's list must not leak in
        assertEquals(2, c.command().size());
        assertThrows(UnsupportedOperationException.class, () -> c.command().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> c.environment().put("B", "2"));
    }

    @Test
    void toBuilderCreatesModifiedCopy() {
        WorkloadConfig a = WorkloadConfig.builder("svc").command("x").env("K", "V").build();
        WorkloadConfig b = a.toBuilder().desiredInstances(3).build();

        assertEquals(1, a.desiredInstances());
        assertEquals(3, b.desiredInstances());
        assertEquals("V", b.environment().get("K"));
        assertNotEquals(a, b);
        assertEquals(a, a.toBuilder().build());
    }

    @Test
    void resourceConfigRejectsNonPositiveValues() {
        assertThrows(IllegalArgumentException.class, () -> new ResourceConfig(0, 128));
        assertThrows(IllegalArgumentException.class, () -> new ResourceConfig(100, -1));
    }
}
