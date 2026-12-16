package com.containercraft.scheduler;

import com.containercraft.config.ResourceConfig;
import com.containercraft.model.WorkerNode;

import java.util.List;
import java.util.Optional;

/**
 * Hands out nodes in turn: node 1, node 2, node 3, node 1, ... A node that cannot take the
 * instance (unhealthy or full) is skipped, and the turn moves past the chosen node.
 *
 * <p>Simple and fair in <em>count</em> of instances, but blind to their size: a node that received
 * several large instances keeps getting its turn.
 *
 * <p>Stateful (it remembers whose turn it is), so each cluster needs its own instance.
 */
public final class RoundRobinScheduler implements Scheduler {

    private int next;

    @Override
    public String name() {
        return "round-robin";
    }

    @Override
    public Optional<WorkerNode> select(List<WorkerNode> nodes, ResourceConfig request) {
        int n = nodes.size();
        for (int k = 0; k < n; k++) {
            int idx = (next + k) % n;
            WorkerNode node = nodes.get(idx);
            if (node.canFit(request)) {
                next = (idx + 1) % n;
                return Optional.of(node);
            }
        }
        return Optional.empty();
    }
}
