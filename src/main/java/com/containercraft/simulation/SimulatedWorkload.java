package com.containercraft.simulation;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * How one simulated workload <em>behaves</em> (spec Module B, SimulatedRunner): what a real program
 * would do on its own, without ContainerCraft.
 *
 * <p>One run of a simulated workload goes like this:
 * <pre>
 *   start --(startupTime)--> ready --(time to failure | runtime)--> exit
 * </pre>
 * <ul>
 *   <li>{@code startupTime}: time from launch until the program is ready. Every restart pays it
 *       again, which is why frequent restarts cost availability.</li>
 *   <li>{@code failure}: when a run crashes after becoming ready (exit code {@code failureExitCode}).</li>
 *   <li>{@code runtime}: if present, a batch job that finishes normally (exit code 0) this long after
 *       becoming ready, unless it crashes first. Empty means a long-running service.</li>
 * </ul>
 * The CPU and memory a run uses are <b>estimates</b> taken from the workload's
 * {@link com.containercraft.config.ResourceConfig}; nothing is measured.
 *
 * @param startupTime     zero or positive
 * @param failure         the failure model (never null)
 * @param runtime         empty for services; otherwise &gt; 0
 * @param failureExitCode exit code reported when a run crashes; must not be 0
 */
public record SimulatedWorkload(Duration startupTime,
                                FailureModel failure,
                                Optional<Duration> runtime,
                                int failureExitCode) {

    /** A long-running service that starts instantly and never fails. */
    public static final SimulatedWorkload STABLE = service(Duration.ZERO, FailureModel.none());

    public SimulatedWorkload {
        Objects.requireNonNull(startupTime, "startupTime");
        Objects.requireNonNull(failure, "failure");
        Objects.requireNonNull(runtime, "runtime");
        if (startupTime.isNegative()) {
            throw new IllegalArgumentException("startupTime must be zero or positive");
        }
        if (runtime.isPresent() && (runtime.get().isZero() || runtime.get().isNegative())) {
            throw new IllegalArgumentException("runtime must be > 0");
        }
        if (failureExitCode == 0) {
            throw new IllegalArgumentException("failureExitCode must not be 0 (0 means success)");
        }
    }

    /** A long-running service with the given startup time and failure model; crashes exit with 1. */
    public static SimulatedWorkload service(Duration startupTime, FailureModel failure) {
        return new SimulatedWorkload(startupTime, failure, Optional.empty(), 1);
    }

    /** A batch job that finishes with exit code 0 after {@code runtime}, unless it fails first. */
    public static SimulatedWorkload job(Duration startupTime, Duration runtime, FailureModel failure) {
        return new SimulatedWorkload(startupTime, failure, Optional.of(runtime), 1);
    }
}
