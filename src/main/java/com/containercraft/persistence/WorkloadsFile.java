package com.containercraft.persistence;

import java.util.List;
import java.util.Map;

/**
 * Contents of {@code workloads.json}: the desired state the user asked for (decision 2: user input,
 * stored separately from the event log that arrives in Phase 6).
 *
 * @param version          file format version, so later phases can change the format safely
 * @param workloads        every deployed workload
 * @param instanceCounters highest instance number used per workload, so ids are never reused
 */
public record WorkloadsFile(int version, List<WorkloadSpec> workloads, Map<String, Long> instanceCounters) {

    public static final int VERSION = 1;

    public WorkloadsFile {
        workloads = workloads == null ? List.of() : List.copyOf(workloads);
        instanceCounters = instanceCounters == null ? Map.of() : Map.copyOf(instanceCounters);
    }

    public static WorkloadsFile empty() {
        return new WorkloadsFile(VERSION, List.of(), Map.of());
    }
}
