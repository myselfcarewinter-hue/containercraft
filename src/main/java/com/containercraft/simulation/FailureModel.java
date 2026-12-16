package com.containercraft.simulation;

import com.containercraft.util.Durations;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * Describes <em>when a simulated run fails</em>. It is a model of the outside world (bugs, bad
 * dependencies), not of ContainerCraft, so it never looks at restart decisions. This matters for
 * Phase 6: replaying an incident under another strategy re-applies the same failure model
 * (decision 8), never the old restart decisions.
 *
 * <p>Implementations (sealed, so the set is closed and {@code switch} can check it is complete):
 * <ul>
 *   <li>{@link None}: the program never fails.</li>
 *   <li>{@link RandomFailure}: each run fails after a random time; the average is {@code mttf}
 *       (mean time to failure). Exponential distribution, drawn from a seeded generator.</li>
 *   <li>{@link CrashLoop}: until {@code until} (measured from the simulation start) every run fails
 *       {@code after} it became ready; after that the fault is gone and runs stay up. This is the
 *       "fault lasts T seconds" model from risk B1.</li>
 * </ul>
 *
 * <p>Text form, used by the CLI: {@code none}, {@code random:mttf=2m},
 * {@code crash-loop:after=3s,until=5m}.
 */
public sealed interface FailureModel {

    /**
     * How long a run survives after it became ready, or empty if it does not fail.
     *
     * @param readySinceStart virtual time from the simulation start to the moment the run is ready
     * @param rng             a generator seeded for exactly this run (see {@link SimulatedRunner})
     */
    Optional<Duration> timeToFailure(Duration readySinceStart, RandomGenerator rng);

    /** Short text form for display, e.g. {@code random:mttf=2m}. */
    String describe();

    record None() implements FailureModel {
        @Override
        public Optional<Duration> timeToFailure(Duration readySinceStart, RandomGenerator rng) {
            return Optional.empty();
        }

        @Override
        public String describe() {
            return "none";
        }
    }

    record RandomFailure(Duration mttf) implements FailureModel {
        public RandomFailure {
            if (mttf == null || mttf.isZero() || mttf.isNegative()) {
                throw new IllegalArgumentException("mttf must be > 0");
            }
        }

        @Override
        public Optional<Duration> timeToFailure(Duration readySinceStart, RandomGenerator rng) {
            // Inverse-transform sampling of the exponential distribution: -mean * ln(1 - u).
            double u = rng.nextDouble();
            long millis = Math.round(-mttf.toMillis() * Math.log(1.0 - u));
            return Optional.of(Duration.ofMillis(Math.max(1, millis)));
        }

        @Override
        public String describe() {
            return "random:mttf=" + Durations.format(mttf);
        }
    }

    record CrashLoop(Duration after, Duration until) implements FailureModel {
        public CrashLoop {
            if (after == null || after.isNegative() || until == null || until.isNegative()) {
                throw new IllegalArgumentException("after and until must be zero or positive");
            }
        }

        @Override
        public Optional<Duration> timeToFailure(Duration readySinceStart, RandomGenerator rng) {
            return readySinceStart.compareTo(until) < 0 ? Optional.of(after) : Optional.empty();
        }

        @Override
        public String describe() {
            return "crash-loop:after=" + Durations.format(after) + ",until=" + Durations.format(until);
        }
    }

    /**
     * Failure model extracted from a recorded incident (Phase 6 replay, risk B1). Times are measured
     * from the simulation start.
     * <ul>
     *   <li>The run that is already up when the fault begins fails at {@code firstFailureAt}.</li>
     *   <li>Every later run that becomes ready before {@code faultEnd} fails {@code uptime} after it
     *       became ready.</li>
     *   <li>Runs that become ready at or after {@code faultEnd} do not fail (the fault is over).</li>
     * </ul>
     * Only the outside conditions are modelled; when restarts happen is left to the strategy under test.
     */
    record Replayed(Duration firstFailureAt, Duration uptime, Duration faultEnd) implements FailureModel {
        public Replayed {
            if (firstFailureAt == null || firstFailureAt.isNegative() || uptime == null || uptime.isNegative()
                    || faultEnd == null || faultEnd.isNegative()) {
                throw new IllegalArgumentException("replay times must be zero or positive");
            }
        }

        @Override
        public Optional<Duration> timeToFailure(Duration readySinceStart, RandomGenerator rng) {
            if (readySinceStart.compareTo(firstFailureAt) < 0) {
                return Optional.of(firstFailureAt.minus(readySinceStart));
            }
            if (readySinceStart.compareTo(faultEnd) < 0) {
                return Optional.of(uptime.isZero() ? Duration.ofMillis(1) : uptime);
            }
            return Optional.empty();
        }

        @Override
        public String describe() {
            return "replayed:first=" + Durations.format(firstFailureAt) + ",uptime=" + Durations.format(uptime)
                    + ",faultEnd=" + Durations.format(faultEnd);
        }
    }

    static FailureModel none() {
        return new None();
    }

    /**
     * Parses the text form.
     *
     * @throws IllegalArgumentException with a message listing what is allowed
     */
    static FailureModel parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("failure model is missing");
        }
        String s = text.trim();
        int colon = s.indexOf(':');
        String name = (colon < 0 ? s : s.substring(0, colon)).toLowerCase(Locale.ROOT);
        Map<String, String> p = new HashMap<>();
        if (colon >= 0) {
            for (String part : s.substring(colon + 1).split(",")) {
                String[] kv = part.split("=", 2);
                if (kv.length != 2 || kv[0].isBlank()) {
                    throw new IllegalArgumentException("bad parameter '" + part + "' in failure model '" + text + "'");
                }
                p.put(kv[0].trim().toLowerCase(Locale.ROOT), kv[1].trim());
            }
        }
        return switch (name) {
            case "none" -> {
                if (!p.isEmpty()) {
                    throw new IllegalArgumentException("'none' takes no parameters");
                }
                yield none();
            }
            case "random" -> {
                if (!p.keySet().equals(java.util.Set.of("mttf"))) {
                    throw new IllegalArgumentException("random needs exactly mttf=<duration>, e.g. random:mttf=2m");
                }
                yield new RandomFailure(Durations.parse(p.get("mttf")));
            }
            case "crash-loop" -> {
                if (!p.keySet().equals(java.util.Set.of("after", "until"))) {
                    throw new IllegalArgumentException(
                            "crash-loop needs after=<duration>,until=<duration>, e.g. crash-loop:after=3s,until=5m");
                }
                yield new CrashLoop(Durations.parse(p.get("after")), Durations.parse(p.get("until")));
            }
            default -> throw new IllegalArgumentException("unknown failure model '" + name
                    + "' (choose none, random:mttf=..., crash-loop:after=...,until=...)");
        };
    }
}
