package com.containercraft.chaos;

import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * One controlled failure to inject (spec Module G). Sealed: exactly the six scenarios of the spec.
 * Every time ({@code at}, {@code from}, {@code until}) is measured from the start of the
 * simulation, so an experiment is fully described by its scenarios and its seed.
 *
 * <p>A <b>target</b> is a workload name (all its instances) or one instance id.
 *
 * <table>
 *   <caption>Text forms (used by the {@code chaos} command)</caption>
 *   <tr><td>{@code crash:target=api-1,at=30s}</td><td>{@link ProcessCrash}</td></tr>
 *   <tr><td>{@code random-crash:p=0.1,every=10s[,target=api][,from=0s][,until=5m]}</td><td>{@link RandomCrash}</td></tr>
 *   <tr><td>{@code startup-delay:target=api,extra=20s,from=1m,until=3m}</td><td>{@link StartupDelay}</td></tr>
 *   <tr><td>{@code resource-spike:target=api,cpu=2,mem=3,at=1m,for=2m}</td><td>{@link ResourceSpike}</td></tr>
 *   <tr><td>{@code node-overload:node=node-1,cpu=2000,mem=6000,at=1m,for=2m}</td><td>{@link NodeOverload}</td></tr>
 *   <tr><td>{@code repeated-failure:target=api-1,times=5,every=10s,at=30s}</td><td>{@link RepeatedFailure}</td></tr>
 * </table>
 */
public sealed interface FailureScenario {

    /** Scenario type name as used in text forms and reports, e.g. {@code random-crash}. */
    String type();

    /** Ends one running instance of the target at {@code at}: the lowest id among the running ones. */
    record ProcessCrash(String target, Duration at) implements FailureScenario {
        public ProcessCrash {
            requireTarget(target);
            requireTime(at, "at");
        }

        @Override public String type() { return "crash"; }
    }

    /**
     * From {@code from}, every {@code every}, each running instance of the target (or of every
     * workload if target is empty) fails with probability {@code probability}, until {@code until}
     * (or the end of the experiment). Each draw is seeded from (seed, tick, instance id).
     */
    record RandomCrash(Optional<String> target, double probability, Duration every, Duration from,
                       Optional<Duration> until) implements FailureScenario {
        public RandomCrash {
            target.ifPresent(FailureScenario::requireTarget);
            if (!(probability > 0 && probability <= 1)) {
                throw new IllegalArgumentException("p must be > 0 and <= 1, was " + probability);
            }
            requirePositive(every, "every");
            requireTime(from, "from");
            until.ifPresent(u -> {
                if (u.compareTo(from) <= 0) {
                    throw new IllegalArgumentException("until must be after from");
                }
            });
        }

        @Override public String type() { return "random-crash"; }
    }

    /** Runs of the workload started between {@code from} and {@code until} need {@code extra} more startup time. */
    record StartupDelay(String target, Duration extra, Duration from, Duration until) implements FailureScenario {
        public StartupDelay {
            requireTarget(target);
            requirePositive(extra, "extra");
            requireTime(from, "from");
            if (until == null || until.compareTo(from) <= 0) {
                throw new IllegalArgumentException("until must be after from");
            }
        }

        @Override public String type() { return "startup-delay"; }
    }

    /**
     * At {@code at}, the estimated CPU / memory use of every running instance of the target is
     * multiplied by the factors, for {@code length}. Too much memory on a node leads to simulated
     * out-of-memory kills.
     */
    record ResourceSpike(String target, double cpuFactor, double memoryFactor, Duration at, Duration length)
            implements FailureScenario {
        public ResourceSpike {
            requireTarget(target);
            if (cpuFactor < 1 || memoryFactor < 1 || (cpuFactor == 1 && memoryFactor == 1)) {
                throw new IllegalArgumentException("cpu and mem factors must be >= 1, and one of them > 1");
            }
            requireTime(at, "at");
            requirePositive(length, "for");
        }

        @Override public String type() { return "resource-spike"; }
    }

    /**
     * At {@code at}, the node gets extra background load (not belonging to any instance) for
     * {@code length}. If memory goes over capacity, instances on the node are killed (simulated OOM).
     */
    record NodeOverload(String node, int extraCpu, int extraMemoryMb, Duration at, Duration length)
            implements FailureScenario {
        public NodeOverload {
            if (node == null || node.isBlank()) {
                throw new IllegalArgumentException("node is missing");
            }
            if (extraCpu < 0 || extraMemoryMb < 0 || (extraCpu == 0 && extraMemoryMb == 0)) {
                throw new IllegalArgumentException("cpu and mem must be >= 0, and one of them > 0");
            }
            requireTime(at, "at");
            requirePositive(length, "for");
        }

        @Override public String type() { return "node-overload"; }
    }

    /**
     * From {@code at}, every {@code every}, if the target instance is running it is crashed, until it
     * has been crashed {@code times} times. Tests restart strategies and crash-loop detection.
     */
    record RepeatedFailure(String target, int times, Duration every, Duration at) implements FailureScenario {
        public RepeatedFailure {
            requireTarget(target);
            if (times < 1) {
                throw new IllegalArgumentException("times must be >= 1");
            }
            requirePositive(every, "every");
            requireTime(at, "at");
        }

        @Override public String type() { return "repeated-failure"; }
    }

    // ------------------------------------------------------------------ validation helpers

    private static void requireTarget(String target) {
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("target is missing");
        }
    }

    private static void requireTime(Duration d, String name) {
        if (d == null || d.isNegative()) {
            throw new IllegalArgumentException(name + " must be zero or positive");
        }
    }

    private static void requirePositive(Duration d, String name) {
        if (d == null || d.isNegative() || d.isZero()) {
            throw new IllegalArgumentException(name + " must be > 0");
        }
    }

    // ------------------------------------------------------------------ text form

    /**
     * Parses the text form (see the table above).
     *
     * @throws IllegalArgumentException with a message naming the problem and the allowed parameters
     */
    static FailureScenario parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("scenario is missing");
        }
        String s = text.trim();
        int colon = s.indexOf(':');
        String type = (colon < 0 ? s : s.substring(0, colon)).toLowerCase(Locale.ROOT);
        Map<String, String> p = new HashMap<>();
        if (colon >= 0) {
            for (String part : s.substring(colon + 1).split(",")) {
                String[] kv = part.split("=", 2);
                if (kv.length != 2 || kv[0].isBlank()) {
                    throw new IllegalArgumentException("bad parameter '" + part + "' in scenario '" + text + "'");
                }
                p.put(kv[0].trim().toLowerCase(Locale.ROOT), kv[1].trim());
            }
        }
        try {
            return switch (type) {
                case "crash" -> {
                    check(p, text, Set.of("target", "at"), Set.of());
                    yield new ProcessCrash(p.get("target"), dur(p.get("at")));
                }
                case "random-crash" -> {
                    check(p, text, Set.of("p", "every"), Set.of("target", "from", "until"));
                    yield new RandomCrash(Optional.ofNullable(p.get("target")), Double.parseDouble(p.get("p")),
                            dur(p.get("every")), dur(p.getOrDefault("from", "0s")),
                            Optional.ofNullable(p.get("until")).map(Durations::parse));
                }
                case "startup-delay" -> {
                    check(p, text, Set.of("target", "extra", "from", "until"), Set.of());
                    yield new StartupDelay(p.get("target"), dur(p.get("extra")), dur(p.get("from")), dur(p.get("until")));
                }
                case "resource-spike" -> {
                    check(p, text, Set.of("target", "at", "for"), Set.of("cpu", "mem"));
                    yield new ResourceSpike(p.get("target"), Double.parseDouble(p.getOrDefault("cpu", "1")),
                            Double.parseDouble(p.getOrDefault("mem", "1")), dur(p.get("at")), dur(p.get("for")));
                }
                case "node-overload" -> {
                    check(p, text, Set.of("node", "at", "for"), Set.of("cpu", "mem"));
                    yield new NodeOverload(p.get("node"), Integer.parseInt(p.getOrDefault("cpu", "0")),
                            Integer.parseInt(p.getOrDefault("mem", "0")), dur(p.get("at")), dur(p.get("for")));
                }
                case "repeated-failure" -> {
                    check(p, text, Set.of("target", "times", "every", "at"), Set.of());
                    yield new RepeatedFailure(p.get("target"), Integer.parseInt(p.get("times")),
                            dur(p.get("every")), dur(p.get("at")));
                }
                default -> throw new IllegalArgumentException("unknown scenario '" + type + "' (choose crash, "
                        + "random-crash, startup-delay, resource-spike, node-overload, repeated-failure)");
            };
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad number in scenario '" + text + "': " + e.getMessage());
        }
    }

    private static void check(Map<String, String> p, String text, Set<String> required, Set<String> optional) {
        for (String r : required) {
            if (!p.containsKey(r)) {
                throw new IllegalArgumentException("scenario '" + text + "' needs " + r + "=...");
            }
        }
        for (String k : p.keySet()) {
            if (!required.contains(k) && !optional.contains(k)) {
                throw new IllegalArgumentException("unknown parameter '" + k + "' in scenario '" + text
                        + "' (allowed: " + String.join(", ", new java.util.TreeSet<>(union(required, optional))) + ")");
            }
        }
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        java.util.Set<String> u = new java.util.HashSet<>(a);
        u.addAll(b);
        return u;
    }

    private static Duration dur(String text) {
        return Durations.parse(text);
    }
}
