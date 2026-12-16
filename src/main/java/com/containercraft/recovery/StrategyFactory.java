package com.containercraft.recovery;

import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Factory pattern: turns the strategy text from a workload config into a fresh strategy object.
 *
 * <pre>
 *   always[:delay=1s]
 *   on-failure[:delay=1s]
 *   backoff[:initial=1s,max=30s,multiplier=2,attempts=5,reset=30s]
 *   circuit-breaker[:threshold=3,window=60s,cooldown=30s,delay=1s,reset=30s,maxOpen=0]
 * </pre>
 * Parameters left out get the defaults shown. Unknown names or parameters are rejected with a
 * message that lists what is allowed.
 */
public final class StrategyFactory {

    public static final List<String> NAMES = List.of("always", "on-failure", "backoff", "circuit-breaker");

    private StrategyFactory() {
    }

    /** @throws IllegalArgumentException if the text is not a valid strategy */
    public static RestartStrategy create(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("restart strategy is missing");
        }
        String s = spec.trim();
        int colon = s.indexOf(':');
        String name = (colon < 0 ? s : s.substring(0, colon)).toLowerCase(Locale.ROOT);
        Map<String, String> p = params(colon < 0 ? "" : s.substring(colon + 1), spec);
        try {
            return switch (name) {
                case "always" -> {
                    allow(p, spec, "delay");
                    yield new AlwaysRestart(dur(p, "delay", "1s"));
                }
                case "on-failure" -> {
                    allow(p, spec, "delay");
                    yield new OnFailureRestart(dur(p, "delay", "1s"));
                }
                case "backoff" -> {
                    allow(p, spec, "initial", "max", "multiplier", "attempts", "reset");
                    yield new ExponentialBackoff(dur(p, "initial", "1s"), dur(p, "max", "30s"),
                            Double.parseDouble(p.getOrDefault("multiplier", "2")),
                            Integer.parseInt(p.getOrDefault("attempts", "5")), dur(p, "reset", "30s"));
                }
                case "circuit-breaker" -> {
                    allow(p, spec, "threshold", "window", "cooldown", "delay", "reset", "maxopen");
                    yield new CircuitBreaker(Integer.parseInt(p.getOrDefault("threshold", "3")),
                            dur(p, "window", "60s"), dur(p, "cooldown", "30s"), dur(p, "delay", "1s"),
                            dur(p, "reset", "30s"), Integer.parseInt(p.getOrDefault("maxopen", "0")));
                }
                default -> throw new IllegalArgumentException("unknown restart strategy '" + name
                        + "' (choose one of " + String.join(", ", NAMES) + ")");
            };
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad number in strategy '" + spec + "': " + e.getMessage());
        }
    }

    /** @throws IllegalArgumentException if the text is not a valid strategy */
    public static void validate(String spec) {
        create(spec);
    }

    private static Map<String, String> params(String text, String spec) {
        Map<String, String> m = new HashMap<>();
        if (text.isBlank()) {
            return m;
        }
        for (String part : text.split(",")) {
            String[] kv = part.split("=", 2);
            if (kv.length != 2 || kv[0].isBlank()) {
                throw new IllegalArgumentException("bad parameter '" + part + "' in strategy '" + spec + "'");
            }
            m.put(kv[0].trim().toLowerCase(Locale.ROOT), kv[1].trim());
        }
        return m;
    }

    private static void allow(Map<String, String> p, String spec, String... names) {
        Set<String> ok = Set.of(names);
        for (String k : p.keySet()) {
            if (!ok.contains(k)) {
                throw new IllegalArgumentException("unknown parameter '" + k + "' in strategy '" + spec
                        + "' (allowed: " + String.join(", ", names) + ")");
            }
        }
    }

    private static Duration dur(Map<String, String> p, String key, String def) {
        return Durations.parse(p.getOrDefault(key, def));
    }
}
