package com.containercraft.persistence;

import java.time.Instant;
import java.util.List;

/**
 * Contents of {@code process-records.json}: a snapshot of every instance, rewritten after each
 * lifecycle change.
 *
 * <p>It is a <em>projection</em> (decision 2): from Phase 6 the append-only event log is the source
 * of truth and this file can be rebuilt from it. In Phase 2 it is used for orphan detection on
 * startup and for humans who want to look at the last known state.
 */
public record ProcessRecordsFile(int version, Instant savedAt, List<ProcessRecord> records) {

    public static final int VERSION = 1;

    public ProcessRecordsFile {
        records = records == null ? List.of() : List.copyOf(records);
    }

    public static ProcessRecordsFile empty() {
        return new ProcessRecordsFile(VERSION, null, List.of());
    }
}
