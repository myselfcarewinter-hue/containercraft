package com.containercraft.scheduler;

import com.containercraft.config.ResourceConfig;
import com.containercraft.model.WorkerNode;

import java.util.List;
import java.util.Optional;

/**
 * Best-fit bin packing: picks the eligible node that will have the <em>least room left</em> after
 * the instance is placed. Nodes are filled one after another, which keeps large free blocks on
 * other nodes for large instances, and keeps nodes empty that could be switched off.
 * The price is uneven load: some nodes are full while others are idle.
 *
 * <p>"Room left" adds the free CPU fraction and the free memory fraction after placement, so a
 * node is a good fit when both resources end up nearly used.
 */
public final class BinPackingScheduler implements Scheduler {

    @Override
    public String name() {
        return "bin-packing";
    }

    @Override
    public Optional<WorkerNode> select(List<WorkerNode> nodes, ResourceConfig request) {
        WorkerNode best = null;
        double bestLeft = Double.MAX_VALUE;
        for (WorkerNode node : nodes) {
            if (!node.canFit(request)) {
                continue;
            }
            double left = (double) (node.availableCpu() - request.cpuMillicores()) / node.cpuCapacity()
                    + (double) (node.availableMemory() - request.memoryMb()) / node.memoryCapacity();
            if (left < bestLeft) {                             // strict '<': first node wins a tie
                bestLeft = left;
                best = node;
            }
        }
        return Optional.ofNullable(best);
    }
}
