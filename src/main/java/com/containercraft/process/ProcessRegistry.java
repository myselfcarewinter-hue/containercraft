package com.containercraft.process;

import com.containercraft.model.Workload;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of deployed workloads, keyed by name (Repository pattern, in memory; the
 * saved copy on disk is handled by {@code FileStateStore}).
 *
 * <p>Thread-safety: backed by a {@link ConcurrentHashMap}; {@link #register} is atomic, so two
 * threads deploying the same name cannot both succeed.
 */
public final class ProcessRegistry {

    private final ConcurrentHashMap<String, Workload> workloads = new ConcurrentHashMap<>();

    /**
     * Adds a workload.
     *
     * @throws IllegalArgumentException if a workload with this name is already registered
     */
    public void register(Workload w) {
        if (workloads.putIfAbsent(w.name(), w) != null) {
            throw new IllegalArgumentException("workload '" + w.name() + "' is already deployed");
        }
    }

    public Optional<Workload> find(String name) {
        return Optional.ofNullable(workloads.get(name));
    }

    /**
     * @throws IllegalArgumentException if no workload has this name
     */
    public Workload get(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException("no workload named '" + name + "'"));
    }

    public Optional<Workload> unregister(String name) {
        return Optional.ofNullable(workloads.remove(name));
    }

    /** All workloads, sorted by name. */
    public List<Workload> all() {
        return workloads.values().stream().sorted(Comparator.comparing(Workload::name)).toList();
    }
}
