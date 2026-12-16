package com.containercraft.config;

/**
 * Requested resources for one instance of a workload.
 *
 * <p><b>Important limitation:</b> these values are <em>scheduling hints</em> used by the
 * simulated scheduler (Phase 4). Java's portable process API cannot enforce CPU or memory
 * quotas on real OS processes, so {@code OsProcessRunner} does not limit anything with them.
 *
 * @param cpuMillicores requested CPU in millicores (1000 = one full core), must be &gt; 0
 * @param memoryMb      requested memory in megabytes, must be &gt; 0
 */
public record ResourceConfig(int cpuMillicores, int memoryMb) {

    /** Default request used when a workload does not specify one. */
    public static final ResourceConfig DEFAULT = new ResourceConfig(250, 128);

    public ResourceConfig {
        if (cpuMillicores <= 0) {
            throw new IllegalArgumentException("cpuMillicores must be > 0, was " + cpuMillicores);
        }
        if (memoryMb <= 0) {
            throw new IllegalArgumentException("memoryMb must be > 0, was " + memoryMb);
        }
    }
}
