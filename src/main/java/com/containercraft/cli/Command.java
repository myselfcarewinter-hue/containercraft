package com.containercraft.cli;

import com.containercraft.config.WorkloadConfig;

/**
 * One parsed shell command (Command pattern, in its simplest Java 21 form). Each record holds the
 * request; {@link CLIApplication} executes it by calling the application service.
 *
 * <p>A <b>sealed</b> interface lists every possible command, so the {@code switch} in
 * {@link CLIApplication#execute} is checked by the compiler: adding a command without handling
 * it is a compile error, not a runtime surprise.
 */
public sealed interface Command {

    record Deploy(WorkloadConfig config) implements Command { }

    record ListAll() implements Command { }

    record Status(String name) implements Command { }

    record Start(String name) implements Command { }

    record Stop(String name) implements Command { }

    record Restart(String name) implements Command { }

    record Scale(String name, int instances) implements Command { }

    record Remove(String name) implements Command { }

    /** Changes the restart strategy of a workload (Phase 3). */
    record SetStrategy(String name, String strategy) implements Command { }

    /** Runs one reconciliation pass now (Phase 3). */
    record Reconcile() implements Command { }

    /** Live metrics since the shell started (Phase 5). @param name null means every workload */
    record Metrics(String name) implements Command { }

    /** Real-process chaos: crash one running instance; does nothing unless {@code confirmed} (Phase 5). */
    record ChaosCrash(String instanceId, boolean confirmed) implements Command { }

    /** {@code events [name] [--last N]} (Phase 6): recorded events of this data directory. */
    record Events(String name, int last) implements Command { }

    /** {@code recommend <workload> [--incident ID] [--compare S]... [--weights W]} (Phase 7). */
    record Recommend(String workload, String incidentId, java.util.List<String> compare,
                     com.containercraft.evaluation.Weights weights) implements Command { }

    /** {@code approve}: apply the pending recommendation (Phase 7). */
    record Approve() implements Command { }

    /** {@code reject}: discard the pending recommendation (Phase 7). */
    record Reject() implements Command { }

    /** {@code incidents} (Phase 6). */
    record Incidents() implements Command { }

    /** {@code incident show <id>} (Phase 6). */
    record IncidentShow(String id) implements Command { }

    /** {@code incident replay <id> [--compare S]... [--duration D]} (Phase 6). */
    record IncidentReplay(String id, java.util.List<String> compare, java.time.Duration duration) implements Command { }

    /** @param instanceId null means "first instance" */
    record Logs(String name, String instanceId, int lines, boolean stderr) implements Command { }

    /** Waits; useful in scripts (for example to give a crashing program time to crash). */
    record Sleep(long millis) implements Command { }

    record Help() implements Command { }

    record Exit() implements Command { }
}
