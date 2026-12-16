package com.containercraft.util;

import java.time.Instant;

/**
 * Source of "now". Code never calls {@code Instant.now()} directly; it asks a TimeProvider.
 *
 * <p>Why: in Phase 4 the simulator runs on a <em>virtual</em> clock so that experiments are
 * deterministic and an hour of simulated failures takes milliseconds of real time. Injecting the
 * clock from day one means real and simulated components share the same code paths.
 */
@FunctionalInterface
public interface TimeProvider {

    Instant now();

    /** The real wall clock. */
    static TimeProvider system() {
        return Instant::now;
    }
}
