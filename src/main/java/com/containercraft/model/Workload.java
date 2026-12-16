package com.containercraft.model;

import com.containercraft.config.WorkloadConfig;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A deployed workload: its desired state ({@link WorkloadConfig} and the manual-stop flag) and its
 * instance slots.
 *
 * <p>{@code stopped} is the user's intent "keep this down". It is saved to disk. While it is true,
 * nothing starts instances of this workload automatically: not the restore-on-startup code in
 * Phase 2, and not the recovery/reconciliation code in Phase 3 (spec constraint 9).
 *
 * <p>Thread-safety: {@code config} and {@code stopped} are volatile (single writes, read from many
 * threads); instances live in a concurrent sorted map so listing never needs a lock.
 *
 * <p><b>Workload lock (Phase 3):</b> {@link #lock()} is held by every user action that adds, starts
 * or removes slots (deploy, start, stop, scale, remove) and by the reconciliation engine while it
 * works on this workload. The reconciler only uses {@code tryLock()}, so it skips a workload the
 * user is changing right now instead of creating duplicate replicas ("prevent concurrent
 * reconciliation races" in the spec).
 */
public final class Workload {

    private volatile WorkloadConfig config;
    private volatile boolean stopped;
    private final ReentrantLock lock = new ReentrantLock();
    private final ConcurrentSkipListMap<String, ProcessInstance> instances = new ConcurrentSkipListMap<>(
            Comparator.comparingInt(ProcessInstance::numberOf).thenComparing(Comparator.naturalOrder()));

    public Workload(WorkloadConfig config) {
        this.config = config;
    }

    public String name()           { return config.name(); }
    public WorkloadConfig config() { return config; }

    /** Replaces the desired state (for example a new instance count). The name cannot change. */
    public void updateConfig(WorkloadConfig c) {
        if (!c.name().equals(config.name())) {
            throw new IllegalArgumentException("cannot rename a workload");
        }
        this.config = c;
    }

    /** Lock for changes to the set of slots; see the class comment. */
    public ReentrantLock lock()       { return lock; }

    public boolean isStopped()        { return stopped; }
    public void setStopped(boolean s) { this.stopped = s; }

    public void addInstance(ProcessInstance i)           { instances.put(i.instanceId(), i); }
    public void removeInstance(String id)                { instances.remove(id); }
    public Optional<ProcessInstance> instance(String id) { return Optional.ofNullable(instances.get(id)); }

    /** Instances ordered by number (name-1, name-2, ..., name-10). */
    public List<ProcessInstance> instances() { return List.copyOf(instances.values()); }
}
