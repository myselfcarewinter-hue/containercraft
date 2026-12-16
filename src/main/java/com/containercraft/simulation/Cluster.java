package com.containercraft.simulation;

import com.containercraft.config.ResourceConfig;
import com.containercraft.model.WorkerNode;
import com.containercraft.scheduler.Scheduler;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The simulated worker nodes plus the {@link Scheduler} that places instances on them.
 *
 * <p>Responsibilities:
 * <ul>
 *   <li>{@link #place}: asks the scheduler for a node and records the placement, or reports that
 *       the instance could not be placed.</li>
 *   <li>{@link #release}: frees the resources of an instance that ended.</li>
 *   <li>Counts attempts, successful placements and rejections, and measures how long the scheduler
 *       took to decide. That time is <b>real</b> (wall-clock nanoseconds of the Java code), not
 *       virtual time, and is the only real measurement in the simulation.</li>
 * </ul>
 * Not thread-safe; used by the single-threaded simulation only.
 */
public final class Cluster {

    private final List<WorkerNode> nodes;
    private final Scheduler scheduler;
    private final Map<String, WorkerNode> placements = new HashMap<>();
    private long attempts;
    private long rejections;
    private long schedulingNanos;

    public Cluster(List<WorkerNode> nodes, Scheduler scheduler) {
        if (nodes == null || nodes.isEmpty()) {
            throw new IllegalArgumentException("a cluster needs at least one node");
        }
        long distinct = nodes.stream().map(WorkerNode::id).distinct().count();
        if (distinct != nodes.size()) {
            throw new IllegalArgumentException("node ids must be unique");
        }
        this.nodes = List.copyOf(nodes);
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    public List<WorkerNode> nodes() { return nodes; }
    public Scheduler scheduler()    { return scheduler; }

    /**
     * Places an instance on the node the scheduler picks.
     *
     * @return the node, or empty if no node can take it (counted as a rejection)
     * @throws IllegalStateException if the instance is already placed
     */
    public Optional<WorkerNode> place(String instanceId, ResourceConfig request) {
        if (placements.containsKey(instanceId)) {
            throw new IllegalStateException(instanceId + " is already placed on " + placements.get(instanceId).id());
        }
        attempts++;
        long t0 = System.nanoTime();
        Optional<WorkerNode> chosen = scheduler.select(nodes, request);
        schedulingNanos += System.nanoTime() - t0;
        if (chosen.isEmpty()) {
            rejections++;
            return Optional.empty();
        }
        chosen.get().place(instanceId, request);
        placements.put(instanceId, chosen.get());
        return chosen;
    }

    /** Frees an instance's resources. Returns false if it was not placed. */
    public boolean release(String instanceId) {
        WorkerNode n = placements.remove(instanceId);
        return n != null && n.release(instanceId);
    }

    /**
     * Simulated out-of-memory rule (Phase 5): if a node's estimated memory use is above its capacity,
     * returns the instances that must end so that it fits again, newest placement first (the last
     * instance placed is the first to go). Changes nothing; the caller ends the instances.
     */
    public List<String> memoryVictims(WorkerNode node) {
        List<String> victims = new java.util.ArrayList<>();
        int over = node.usedMemory() - node.memoryCapacity();
        for (String id : node.newestFirst()) {
            if (over <= 0) {
                break;
            }
            victims.add(id);
            over -= node.memoryOf(id);
        }
        return victims;
    }

    /** Looks a node up by id. */
    public Optional<WorkerNode> node(String nodeId) {
        return nodes.stream().filter(n -> n.id().equals(nodeId)).findFirst();
    }

    /** The node an instance is placed on, if any. */
    public Optional<WorkerNode> nodeOf(String instanceId) {
        return Optional.ofNullable(placements.get(instanceId));
    }

    public long attempts()        { return attempts; }
    public long placed()          { return attempts - rejections; }
    public long rejections()      { return rejections; }
    public long schedulingNanos() { return schedulingNanos; }

    /** Placed / attempted, from 0.0 to 1.0 (1.0 when nothing was attempted yet). */
    public double successRate() {
        return attempts == 0 ? 1.0 : (double) placed() / attempts;
    }

    /** Mean of the node loads now (0.0 to 1.0). */
    public double meanLoad() {
        return nodes.stream().mapToDouble(WorkerNode::load).average().orElse(0);
    }

    /**
     * Load imbalance now: the standard deviation of node loads. 0.0 means every node is exactly as
     * full as the others; larger means some nodes carry much more than others.
     */
    public double loadImbalance() {
        double mean = meanLoad();
        double var = nodes.stream().mapToDouble(n -> (n.load() - mean) * (n.load() - mean)).average().orElse(0);
        return Math.sqrt(var);
    }
}
