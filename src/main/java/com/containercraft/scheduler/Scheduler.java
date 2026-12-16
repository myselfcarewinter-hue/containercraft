package com.containercraft.scheduler;

import com.containercraft.config.ResourceConfig;
import com.containercraft.model.WorkerNode;

import java.util.List;
import java.util.Optional;

/**
 * Chooses the worker node for a new instance (spec Module F). Strategy pattern: the simulated
 * cluster holds one Scheduler and can be given another without other code changing.
 *
 * <p><b>Rules every implementation follows:</b>
 * <ul>
 *   <li>Only <em>eligible</em> nodes are chosen: healthy and with enough free CPU <b>and</b> memory
 *       ({@link WorkerNode#canFit}). Capacity is a hard limit for all three schedulers; they differ
 *       only in <em>which</em> eligible node they pick.</li>
 *   <li>If no node is eligible the result is empty, and the caller reports the workload as not
 *       placed (spec: "reject or report workloads that cannot be placed").</li>
 *   <li>Ties are broken by node order, so results are deterministic.</li>
 *   <li>{@code select} does not change the nodes; the caller places the instance.</li>
 * </ul>
 *
 * <p>Not to be confused with {@link com.containercraft.util.TaskScheduler}, which runs tasks later.
 */
public interface Scheduler {

    /** Short name used in reports and on the command line, e.g. {@code least-loaded}. */
    String name();

    /**
     * @param nodes   all nodes of the cluster, in a fixed order
     * @param request CPU and memory the new instance asks for
     * @return the chosen node, or empty if no node can take the instance
     */
    Optional<WorkerNode> select(List<WorkerNode> nodes, ResourceConfig request);
}
