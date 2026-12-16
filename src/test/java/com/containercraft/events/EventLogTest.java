package com.containercraft.events;

import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 6: append-only JSON Lines event log with sequence numbers, CRC32 and crash recovery. */
class EventLogTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private Path dir;
    private Path file;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-eventlog-test");
        file = dir.resolve("events.jsonl");
    }

    @AfterEach
    void tearDown() throws IOException {
        TestFiles.deleteRecursively(dir);
    }

    private static DomainEvent event(int n) {
        return new DomainEvent("id-" + n, EventType.PROCESS_CRASHED, T0.plusSeconds(n), "api", "api-1",
                n % 2 == 0 ? "exp-1" : null, Map.of("from", "RUNNING", "to", "FAILED", "exitCode", "3",
                "reason", "exit code 3 \"quoted\" \\ and ünïcode"));
    }

    @Test
    void appendsInOrderAndReadsEveryFieldBack() throws IOException {
        try (EventLog log = new EventLog(file, true)) {
            for (int i = 1; i <= 5; i++) {
                assertEquals(i, log.append(event(i)));
            }
        }
        List<EventLog.Stored> all = EventLog.read(file);
        assertEquals(5, all.size());
        for (int i = 0; i < 5; i++) {
            assertEquals(i + 1, all.get(i).seq());
            assertEquals(event(i + 1), all.get(i).event(), "round trip keeps every field, also quotes and unicode");
        }
        DomainEvent workloadLevel = new DomainEvent("w", EventType.WORKLOAD_CREATED, T0, "api", null, null, Map.of());
        try (EventLog log = new EventLog(file, false)) {
            assertEquals(6, log.append(workloadLevel), "a reopened log continues the sequence");
        }
        assertEquals(workloadLevel, EventLog.read(file).get(5).event());
    }

    @Test
    void eachLineIsJsonWithSeqAndTheCrcOfItsEvent() throws IOException {
        try (EventLog log = new EventLog(file, false)) {
            log.append(event(1));
        }
        String line = Files.readAllLines(file, StandardCharsets.UTF_8).get(0);
        assertTrue(line.startsWith("{\"seq\":1,\"crc\":\""), line);
        String json = line.substring(line.indexOf("\"event\":") + 8, line.length() - 1);
        assertEquals(EventLog.crc(json), line.substring(16, 24));
        assertTrue(json.contains("\"v\":1"), "schema version is written: " + json);
    }

    @Test
    void anUnfinishedLastLineIsCutOffAndTheLogContinues() throws IOException {
        try (EventLog log = new EventLog(file, false)) {
            log.append(event(1));
            log.append(event(2));
        }
        long good = Files.size(file);
        String partial = EventLog.line(3, event(3));
        Files.writeString(file, partial.substring(0, partial.length() / 2), StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);                // power cut in the middle of a write

        assertEquals(2, EventLog.read(file).size(), "offline readers skip the damaged tail");
        try (EventLog log = new EventLog(file, false)) {
            EventLog.Recovery r = log.recover();
            assertTrue(r.repaired());
            assertEquals(2, r.events());
            assertTrue(r.detail().contains("no end"), r.detail());
            assertEquals(good, Files.size(file), "file cut back to the last good line");
            assertEquals(3, log.append(event(3)), "the next event gets the next sequence number");
        }
        assertEquals(3, EventLog.read(file).size());
    }

    @Test
    void aCompleteLastLineWithAWrongCrcIsAlsoCutOff() throws IOException {
        try (EventLog log = new EventLog(file, false)) {
            log.append(event(1));
            log.append(event(2));
        }
        List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        lines.set(1, lines.get(1).replace("exit code 3", "exit code 4"));       // changed bytes, old CRC
        Files.write(file, lines, StandardCharsets.UTF_8);
        try (EventLog log = new EventLog(file, false)) {
            EventLog.Recovery r = log.recover();
            assertTrue(r.repaired());
            assertTrue(r.detail().contains("CRC"), r.detail());
            assertEquals(1, r.events());
        }
    }

    @Test
    void damageBeforeTheLastLineIsRefusedAndNothingIsChanged() throws IOException {
        try (EventLog log = new EventLog(file, false)) {
            for (int i = 1; i <= 3; i++) {
                log.append(event(i));
            }
        }
        List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        lines.set(1, lines.get(1).replace("\"api\"", "\"apx\""));
        Files.write(file, lines, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);

        try (EventLog log = new EventLog(file, false)) {
            CorruptEventLogException e = assertThrows(CorruptEventLogException.class, log::recover);
            assertTrue(e.getMessage().contains("line 2") && e.getMessage().contains("CRC"), e.getMessage());
            assertThrows(CorruptEventLogException.class, () -> log.append(event(4)), "no appends to a damaged log");
        }
        assertThrows(CorruptEventLogException.class, () -> EventLog.read(file));
        assertArrayEquals(before, Files.readAllBytes(file), "the damaged log is left as it was");
    }

    @Test
    void aGapInTheSequenceIsDetected() throws IOException {
        Files.writeString(file, EventLog.line(1, event(1)) + "\n" + EventLog.line(3, event(3)) + "\n"
                + EventLog.line(4, event(4)) + "\n", StandardCharsets.UTF_8);
        CorruptEventLogException e = assertThrows(CorruptEventLogException.class, () -> EventLog.read(file));
        assertTrue(e.getMessage().contains("seq 3, expected 2"), e.getMessage());
    }

    @Test
    void aNewerSchemaVersionIsRefusedWithAClearMessage() throws IOException {
        String json = EventLog.toJson(event(1)).replace("\"v\":1", "\"v\":2");
        String line = "{\"seq\":1,\"crc\":\"" + EventLog.crc(json) + "\",\"event\":" + json + "}";
        Files.writeString(file, line + "\n" + EventLog.line(2, event(2)) + "\n", StandardCharsets.UTF_8);
        CorruptEventLogException e = assertThrows(CorruptEventLogException.class, () -> EventLog.read(file));
        assertTrue(e.getMessage().contains("schema version 2"), e.getMessage());
    }

    @Test
    void concurrentAppendsGetUniqueGaplessSequenceNumbers() throws Exception {
        int threads = 4;
        int each = 200;
        try (EventLog log = new EventLog(file, false)) {
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    int base = t * each;
                    futures.add(pool.submit(() -> {
                        for (int i = 1; i <= each; i++) {
                            log.append(event(base + i));
                        }
                        return null;
                    }));
                }
                for (Future<?> f : futures) {
                    f.get();
                }
            } finally {
                pool.shutdownNow();
            }
        }
        List<EventLog.Stored> all = EventLog.read(file);
        assertEquals(threads * each, all.size());
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < all.size(); i++) {
            assertEquals(i + 1, all.get(i).seq());
            ids.add(all.get(i).event().id());
        }
        assertEquals(threads * each, ids.size(), "no event lost or duplicated");
    }

    @Test
    void anInterruptedWriterNeitherLosesItsEventNorBreaksTheLog() throws Exception {
        // Shutdown interrupts the control thread (shutdownNow). FileChannel closes itself when the
        // writing thread is interrupted; the log must still record the event and stay usable.
        try (EventLog log = new EventLog(file, false)) {
            log.append(event(1));
            Thread writer = new Thread(() -> {
                Thread.currentThread().interrupt();
                try {
                    log.append(event(2));
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
                assertTrue(Thread.currentThread().isInterrupted(), "the interrupt is kept for the caller");
            });
            List<Throwable> failed = new ArrayList<>();
            writer.setUncaughtExceptionHandler((t, e) -> failed.add(e));
            writer.start();
            writer.join(10_000);
            assertTrue(failed.isEmpty(), () -> "writer failed: " + failed);
            log.append(event(3));                              // another thread can still write
        }
        List<EventLog.Stored> all = EventLog.read(file);
        assertEquals(List.of("id-1", "id-2", "id-3"), all.stream().map(s -> s.event().id()).toList());
        assertEquals(List.of(1L, 2L, 3L), all.stream().map(EventLog.Stored::seq).toList());
    }

    @Test
    void aClosedLogRefusesWritesWithAClearMessage() throws IOException {
        EventLog log = new EventLog(file, false);
        log.append(event(1));
        log.close();
        EventLog.ClosedException e = assertThrows(EventLog.ClosedException.class, () -> log.append(event(2)));
        assertTrue(e.getMessage().contains("closed"), e.getMessage());
        assertEquals(1, EventLog.read(file).size(), "nothing written after close");
    }
}
