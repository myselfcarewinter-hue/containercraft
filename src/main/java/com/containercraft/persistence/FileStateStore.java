package com.containercraft.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Saves state as JSON files under one data directory (default {@code cc-data/}):
 * <pre>
 *   workloads.json          desired state: deployed workloads + instance-id counters
 *   process-records.json    last known state, PID and OS start time of every instance
 *   logs/&lt;workload&gt;/       stdout / stderr of each instance (written by OsProcessRunner)
 * </pre>
 * Later phases add {@code events/events.jsonl} (Phase 6) and {@code reports/} (Phase 7).
 *
 * <p>Every save replaces the file atomically (see {@link JsonFiles}). A file with a newer format
 * version than this program understands is refused instead of being misread and overwritten.
 *
 * <p>Thread-safety: methods are synchronized, so two threads never write the same file at once.
 */
public final class FileStateStore implements StateStore {

    private final Path dataDir;
    private final Path workloadsFile;
    private final Path recordsFile;

    public FileStateStore(Path dataDir) {
        this.dataDir = dataDir;
        this.workloadsFile = dataDir.resolve("workloads.json");
        this.recordsFile = dataDir.resolve("process-records.json");
    }

    public Path dataDir()            { return dataDir; }
    public Path workloadsFile()      { return workloadsFile; }
    public Path processRecordsFile() { return recordsFile; }
    public Path logsDir()            { return dataDir.resolve("logs"); }

    @Override
    public synchronized WorkloadsFile loadWorkloads() throws IOException {
        if (!Files.exists(workloadsFile)) {
            return WorkloadsFile.empty();
        }
        WorkloadsFile f = JsonFiles.read(workloadsFile, WorkloadsFile.class);
        checkVersion(workloadsFile, f.version(), WorkloadsFile.VERSION);
        return f;
    }

    @Override
    public synchronized void saveWorkloads(WorkloadsFile file) throws IOException {
        JsonFiles.write(workloadsFile, file);
    }

    @Override
    public synchronized ProcessRecordsFile loadProcessRecords() throws IOException {
        if (!Files.exists(recordsFile)) {
            return ProcessRecordsFile.empty();
        }
        ProcessRecordsFile f = JsonFiles.read(recordsFile, ProcessRecordsFile.class);
        checkVersion(recordsFile, f.version(), ProcessRecordsFile.VERSION);
        return f;
    }

    @Override
    public synchronized void saveProcessRecords(ProcessRecordsFile file) throws IOException {
        JsonFiles.write(recordsFile, file);
    }

    private static void checkVersion(Path file, int found, int supported) throws IOException {
        if (found < 1 || found > supported) {
            throw new IOException(file + " has format version " + found
                    + "; this program understands version 1 to " + supported);
        }
    }
}
