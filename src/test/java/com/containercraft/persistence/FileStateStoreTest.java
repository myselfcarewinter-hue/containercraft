package com.containercraft.persistence;

import com.containercraft.config.ConfigValidationException;
import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileStateStoreTest {

    private Path dir;
    private FileStateStore store;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-store-test");
        store = new FileStateStore(dir.resolve("data"));     // does not exist yet: created on save
    }

    @AfterEach
    void tearDown() throws IOException {
        TestFiles.deleteRecursively(dir);
    }

    private static WorkloadConfig sampleConfig() {
        return WorkloadConfig.builder("payment-service")
                .command("python", "app.py", "--port", "8080")
                .workingDirectory(Path.of("samples"))
                .env("MODE", "test")
                .desiredInstances(3)
                .resources(new ResourceConfig(500, 256))
                .restartStrategy("on-failure")
                .stopGracePeriod(Duration.ofSeconds(2))
                .build();
    }

    @Test
    void missingFilesLoadAsEmpty() throws IOException {
        assertEquals(WorkloadsFile.empty(), store.loadWorkloads());
        assertEquals(ProcessRecordsFile.empty(), store.loadProcessRecords());
    }

    @Test
    void workloadsRoundTripWithoutLosingAnything() throws IOException {
        WorkloadsFile saved = new WorkloadsFile(WorkloadsFile.VERSION,
                List.of(WorkloadSpec.from(sampleConfig(), true)), Map.of("payment-service", 5L));
        store.saveWorkloads(saved);

        WorkloadsFile loaded = store.loadWorkloads();

        assertEquals(saved, loaded);
        assertEquals(sampleConfig(), loaded.workloads().get(0).toConfig());
        assertTrue(loaded.workloads().get(0).stopped());
    }

    @Test
    void processRecordsRoundTripIncludingInstants() throws IOException {
        Instant osStart = Instant.parse("2026-12-09T08:30:00.123Z");
        ProcessRecordsFile saved = new ProcessRecordsFile(ProcessRecordsFile.VERSION, Instant.parse("2026-12-09T09:00:00Z"),
                List.of(new ProcessRecord("api-1", "api", LifecycleState.RUNNING, 4242, osStart, 2, 1, 1, null),
                        new ProcessRecord("api-2", "api", LifecycleState.FAILED, -1, null, 0, 0, null, "launch failed")));
        store.saveProcessRecords(saved);

        ProcessRecordsFile loaded = store.loadProcessRecords();
        assertEquals(saved, loaded);
        assertEquals(4242, loaded.records().get(0).identity().orElseThrow().pid());
        assertTrue(loaded.records().get(1).identity().isEmpty());
        // Human-readable format: ISO-8601 instants, not numbers.
        assertTrue(Files.readString(store.processRecordsFile()).contains("\"2026-12-09T08:30:00.123Z\""));
    }

    @Test
    void saveReplacesFileAndLeavesNoTempFiles() throws IOException {
        store.saveWorkloads(new WorkloadsFile(1, List.of(WorkloadSpec.from(sampleConfig(), false)), Map.of()));
        store.saveWorkloads(WorkloadsFile.empty());

        assertEquals(WorkloadsFile.empty(), store.loadWorkloads());
        try (Stream<Path> files = Files.list(store.dataDir())) {
            assertEquals(List.of("workloads.json"), files.map(p -> p.getFileName().toString()).toList());
        }
    }

    @Test
    void corruptFileGivesClearErrorAndIsNotOverwritten() throws IOException {
        Files.createDirectories(store.dataDir());
        Files.writeString(store.workloadsFile(), "{ \"version\": 1, \"workloads\": [ {");

        IOException e = assertThrows(IOException.class, store::loadWorkloads);
        assertTrue(e.getMessage().startsWith("cannot parse"), e.getMessage());
        assertTrue(e.getMessage().contains("workloads.json"), e.getMessage());
        assertEquals("{ \"version\": 1, \"workloads\": [ {", Files.readString(store.workloadsFile()));
    }

    @Test
    void phase2FilesWithoutPhase3FieldsStillLoad() throws IOException {
        // Written by Phase 2: no "healthCheck" in the workload, no "restarts" in the record.
        Files.createDirectories(store.dataDir());
        Files.writeString(store.workloadsFile(), """
                {"version": 1, "instanceCounters": {"web": 2}, "workloads": [ {
                  "name": "web", "command": ["python", "app.py"], "environment": {},
                  "desiredInstances": 1, "cpuMillicores": 250, "memoryMb": 128,
                  "restartStrategy": "always", "stopGraceMs": 5000, "stopped": false } ] }
                """);
        Files.writeString(store.processRecordsFile(), """
                {"version": 1, "savedAt": "2026-12-09T09:00:00Z", "records": [ {
                  "instanceId": "web-1", "workload": "web", "state": "RUNNING", "pid": 77, "runs": 1 } ] }
                """);
        WorkloadSpec spec = store.loadWorkloads().workloads().get(0);
        assertEquals("alive", spec.toConfig().healthCheck().spec());
        assertEquals(0, store.loadProcessRecords().records().get(0).restarts());
    }

    @Test
    void newerFormatVersionIsRefused() throws IOException {
        Files.createDirectories(store.dataDir());
        Files.writeString(store.workloadsFile(), "{\"version\": 99, \"workloads\": []}");
        IOException e = assertThrows(IOException.class, store::loadWorkloads);
        assertTrue(e.getMessage().contains("format version 99"), e.getMessage());
    }

    @Test
    void handEditedInvalidWorkloadIsRejectedOnLoad() {
        WorkloadSpec bad = new WorkloadSpec("Bad Name", List.of(), null, Map.of(), 1, 250, 128, "always", 5000, "alive", false);
        assertThrows(ConfigValidationException.class, bad::toConfig);
    }

    @Test
    void unknownFieldsAreIgnored() throws IOException {
        Files.createDirectories(store.dataDir());
        Files.writeString(store.workloadsFile(),
                "{\"version\":1,\"futureField\":true,\"workloads\":[],\"instanceCounters\":{\"a\":2}}");
        assertEquals(Map.of("a", 2L), store.loadWorkloads().instanceCounters());
        assertFalse(store.loadWorkloads().instanceCounters().isEmpty());
    }
}
