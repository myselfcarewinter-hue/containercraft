package com.containercraft.util;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Generates identifiers.
 *
 * <ul>
 *   <li>Instance IDs are human-readable: {@code payment-service-1}, {@code payment-service-2} ...</li>
 *   <li>{@link #uuid()} is for events (Phase 6), where global uniqueness matters more than readability.</li>
 * </ul>
 *
 * <p>Thread-safety: safe. {@link ConcurrentHashMap#computeIfAbsent} and {@link AtomicLong} make
 * concurrent calls for the same workload return distinct numbers.
 *
 * <p>Phase 2: the counters are saved to {@code workloads.json} ({@link #snapshot()}) and restored on
 * startup ({@link #ensureAbove}), so an instance id is never reused across ContainerCraft restarts.
 * Reusing one would mix the log files of two different runs.
 */
public final class IdGenerator {

    private final ConcurrentHashMap<String, AtomicLong> counters = new ConcurrentHashMap<>();

    public String nextInstanceId(String workloadName) {
        long n = counters.computeIfAbsent(workloadName, k -> new AtomicLong()).incrementAndGet();
        return workloadName + "-" + n;
    }

    /**
     * Makes sure the next id for {@code workloadName} is greater than {@code used}. Called on
     * startup with the highest number found in the saved state.
     */
    public void ensureAbove(String workloadName, long used) {
        counters.computeIfAbsent(workloadName, k -> new AtomicLong()).accumulateAndGet(used, Math::max);
    }

    /** Highest number handed out so far for every workload, sorted by name. */
    public Map<String, Long> snapshot() {
        Map<String, Long> m = new TreeMap<>();
        counters.forEach((k, v) -> m.put(k, v.get()));
        return m;
    }

    public static String uuid() {
        return UUID.randomUUID().toString();
    }
}
