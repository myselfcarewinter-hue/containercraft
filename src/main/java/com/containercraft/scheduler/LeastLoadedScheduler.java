package com.containercraft.scheduler;

import com.containercraft.config.ResourceConfig;
import com.containercraft.model.WorkerNode;

import java.util.List;
import java.util.Optional;

/**
 * Picks the eligible node with the lowest current load, where load is the fuller of estimated CPU
 * and memory use ({@link WorkerNode#load()}). This spreads instances out, so nodes stay evenly
 * loaded, but it can leave every node half full, with no room left for a large instance.
 */
public final class LeastLoadedScheduler implements Scheduler {

    @Override
    public String name() {
        return "least-loaded";
    }

    @Override
    public Optional<WorkerNode> select(List<WorkerNode> nodes, ResourceConfig request) {
        WorkerNode best = null;
        for (WorkerNode node : nodes) {
            if (node.canFit(request) && (best == null || node.load() < best.load())) {
                best = node;                                   // strict '<': first node wins a tie
            }
        }
        return Optional.ofNullable(best);
    }
}
