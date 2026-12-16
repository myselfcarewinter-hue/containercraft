package com.containercraft.scheduler;

import java.util.List;
import java.util.Locale;

/**
 * Factory pattern: turns a scheduler name into a fresh {@link Scheduler}. A fresh object every
 * time matters because {@link RoundRobinScheduler} remembers whose turn it is.
 */
public final class SchedulerFactory {

    public static final List<String> NAMES = List.of("round-robin", "least-loaded", "bin-packing");

    private SchedulerFactory() {
    }

    /** @throws IllegalArgumentException for an unknown name, listing the valid ones */
    public static Scheduler create(String name) {
        String n = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        return switch (n) {
            case "round-robin" -> new RoundRobinScheduler();
            case "least-loaded" -> new LeastLoadedScheduler();
            case "bin-packing" -> new BinPackingScheduler();
            default -> throw new IllegalArgumentException("unknown scheduler '" + name
                    + "' (choose one of " + String.join(", ", NAMES) + ")");
        };
    }
}
