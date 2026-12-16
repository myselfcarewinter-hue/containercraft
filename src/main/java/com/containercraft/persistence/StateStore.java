package com.containercraft.persistence;

import java.io.IOException;

/**
 * Repository abstraction for saved state (spec: Abstraction / Repository pattern). The rest of the
 * program does not know where or how state is stored. {@link FileStateStore} is the implementation
 * (files only, decision 9).
 */
public interface StateStore {

    /** @return the saved workloads, or {@link WorkloadsFile#empty()} if nothing was saved yet */
    WorkloadsFile loadWorkloads() throws IOException;

    void saveWorkloads(WorkloadsFile file) throws IOException;

    /** @return the saved process records, or {@link ProcessRecordsFile#empty()} if none */
    ProcessRecordsFile loadProcessRecords() throws IOException;

    void saveProcessRecords(ProcessRecordsFile file) throws IOException;
}
