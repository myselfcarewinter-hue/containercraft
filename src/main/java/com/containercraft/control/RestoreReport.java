package com.containercraft.control;

import java.util.List;

/**
 * What {@link OrchestrationService#restore} found and did on startup, for the shell to print.
 *
 * @param workloads        names of the workloads loaded from {@code workloads.json}
 * @param started          instance ids started for workloads that were not stopped
 * @param orphansStopped   leftover processes from an earlier run that were verified (PID + start
 *                         time) as ours and stopped
 * @param warnings         problems that did not stop the restore (skipped records, bad entries)
 */
public record RestoreReport(List<String> workloads,
                            List<String> started,
                            List<String> orphansStopped,
                            List<String> warnings) {
}
