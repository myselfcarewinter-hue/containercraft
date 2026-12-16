package com.containercraft.model;

import com.containercraft.config.ResourceConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * A <b>logical</b> worker node (spec Module F). It is a bookkeeping object inside the Java program,
 * not a machine. Its CPU and memory figures are <b>simulated estimates</b>; nothing is measured from
 * real hardware.
 *
 * <p>It keeps: id, CPU capacity, memory capacity, estimated CPU and memory in use, the instances
 * assigned to it, and a health flag. Schedulers read it to choose a node; the cluster calls
 * {@link #place} and {@link #release}.
 *
 * <h2>Estimated usage (Phase 5)</h2>
 * Used = sum of the resource <em>requests</em> of placed instances
 *      + <em>extra</em> usage of single instances (ResourceSpike chaos)
 *      + <em>background</em> load not belonging to any instance (NodeOverload chaos).
 * Placement never goes over capacity ({@link #place} refuses), but extra and background usage can,
 * and then the node is {@link #isOverloaded() overloaded}: load above 1.0, no new placements, and
 * the simulation may end instances to free memory (see {@code Cluster.memoryVictims}).
 *
 * <p>Used totals are kept as running sums, so a scheduling decision is O(number of nodes), even
 * with thousands of instances.
 *
 * <p>Not thread-safe: only the single-threaded simulation uses nodes (decision 3: real mode has one
 * logical node, {@code local}, and needs no placement).
 */
public final class WorkerNode {

    private final String id;
    private final int cpuCapacity;
    private final int memoryCapacity;
    private final Map<String, ResourceConfig> assigned = new LinkedHashMap<>();
    private final Map<String, int[]> extra = new HashMap<>();   // instance id -> {cpu, memory}
    private int usedCpu;
    private int usedMemory;
    private int backgroundCpu;
    private int backgroundMemory;
    private boolean healthy = true;

    /**
     * @param cpuCapacityMillicores CPU capacity in millicores (1000 = one core), &gt; 0
     * @param memoryCapacityMb      memory capacity in MB, &gt; 0
     */
    public WorkerNode(String id, int cpuCapacityMillicores, int memoryCapacityMb) {
        this.id = Objects.requireNonNull(id, "id");
        if (cpuCapacityMillicores <= 0 || memoryCapacityMb <= 0) {
            throw new IllegalArgumentException("node capacities must be > 0");
        }
        this.cpuCapacity = cpuCapacityMillicores;
        this.memoryCapacity = memoryCapacityMb;
    }

    /** A fresh, empty, healthy node with the same id and capacity. Used to repeat an experiment. */
    public WorkerNode emptyCopy() {
        return new WorkerNode(id, cpuCapacity, memoryCapacity);
    }

    public String id()              { return id; }
    public int cpuCapacity()        { return cpuCapacity; }
    public int memoryCapacity()     { return memoryCapacity; }
    public int usedCpu()            { return usedCpu + backgroundCpu; }
    public int usedMemory()         { return usedMemory + backgroundMemory; }
    /** Free CPU; negative when the node is overloaded. */
    public int availableCpu()       { return cpuCapacity - usedCpu(); }
    /** Free memory; negative when the node is overloaded. */
    public int availableMemory()    { return memoryCapacity - usedMemory(); }
    public boolean isHealthy()      { return healthy; }
    public void setHealthy(boolean healthy) { this.healthy = healthy; }

    /** Instance id to its resource request, in placement order. Read-only view. */
    public Map<String, ResourceConfig> assigned() {
        return Collections.unmodifiableMap(assigned);
    }

    public int instanceCount() {
        return assigned.size();
    }

    /** True if the node is healthy and has room for {@code request}. */
    public boolean canFit(ResourceConfig request) {
        return healthy
                && request.cpuMillicores() <= availableCpu()
                && request.memoryMb() <= availableMemory();
    }

    /**
     * Records that an instance now runs here.
     *
     * @throws IllegalStateException if it does not fit or the id is already placed here
     */
    public void place(String instanceId, ResourceConfig request) {
        if (!canFit(request)) {
            throw new IllegalStateException(instanceId + " does not fit on " + this);
        }
        if (assigned.putIfAbsent(instanceId, request) != null) {
            throw new IllegalStateException(instanceId + " is already placed on " + id);
        }
        usedCpu += request.cpuMillicores();
        usedMemory += request.memoryMb();
    }

    /** Frees the resources of an instance (request and extra usage). Returns false if it was not placed here. */
    public boolean release(String instanceId) {
        ResourceConfig r = assigned.remove(instanceId);
        if (r == null) {
            return false;
        }
        clearExtraUsage(instanceId);
        usedCpu -= r.cpuMillicores();
        usedMemory -= r.memoryMb();
        return true;
    }

    /**
     * Sets the extra estimated usage of a placed instance above its request (ResourceSpike). Replaces
     * any earlier extra of that instance. May push the node over capacity.
     *
     * @return false if the instance is not placed here (nothing changes)
     */
    public boolean setExtraUsage(String instanceId, int extraCpu, int extraMemoryMb) {
        if (!assigned.containsKey(instanceId)) {
            return false;
        }
        if (extraCpu < 0 || extraMemoryMb < 0) {
            throw new IllegalArgumentException("extra usage must be >= 0");
        }
        clearExtraUsage(instanceId);
        extra.put(instanceId, new int[]{extraCpu, extraMemoryMb});
        usedCpu += extraCpu;
        usedMemory += extraMemoryMb;
        return true;
    }

    /** Removes the extra usage of an instance (end of a spike). Harmless if there is none. */
    public void clearExtraUsage(String instanceId) {
        int[] e = extra.remove(instanceId);
        if (e != null) {
            usedCpu -= e[0];
            usedMemory -= e[1];
        }
    }

    /** Estimated memory of one placed instance: request + extra (0 if not placed). */
    public int memoryOf(String instanceId) {
        ResourceConfig r = assigned.get(instanceId);
        if (r == null) {
            return 0;
        }
        int[] e = extra.get(instanceId);
        return r.memoryMb() + (e == null ? 0 : e[1]);
    }

    /** Sets load that belongs to no instance (NodeOverload). 0, 0 removes it. May exceed capacity. */
    public void setBackgroundLoad(int cpu, int memoryMb) {
        if (cpu < 0 || memoryMb < 0) {
            throw new IllegalArgumentException("background load must be >= 0");
        }
        this.backgroundCpu = cpu;
        this.backgroundMemory = memoryMb;
    }

    /** True when estimated CPU or memory use is above capacity. */
    public boolean isOverloaded() {
        return usedCpu() > cpuCapacity || usedMemory() > memoryCapacity;
    }

    /** Instance ids, newest placement first. */
    public List<String> newestFirst() {
        List<String> ids = new ArrayList<>(assigned.keySet());
        Collections.reverse(ids);
        return ids;
    }

    public double cpuUtilization()    { return (double) usedCpu() / cpuCapacity; }
    public double memoryUtilization() { return (double) usedMemory() / memoryCapacity; }

    /** Load = the fuller of CPU and memory: 0.0 empty, 1.0 full, above 1.0 overloaded. */
    public double load() {
        return Math.max(cpuUtilization(), memoryUtilization());
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "%s cpu %d/%dm mem %d/%dMB, %d instances%s%s",
                id, usedCpu(), cpuCapacity, usedMemory(), memoryCapacity, assigned.size(),
                isOverloaded() ? ", OVERLOADED" : "", healthy ? "" : ", UNHEALTHY");
    }
}
