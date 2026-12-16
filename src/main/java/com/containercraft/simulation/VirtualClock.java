package com.containercraft.simulation;

import com.containercraft.util.TimeProvider;

import java.time.Duration;
import java.time.Instant;

/**
 * A clock that only moves when the {@link SimulationEngine} moves it.
 *
 * <p>Because every component asks a {@link TimeProvider} for "now" (never {@code Instant.now()}),
 * the real ProcessManager and RecoveryManager read this clock when they run inside a simulation.
 * One hour of simulated failures then takes milliseconds of real time and is exactly repeatable.
 *
 * <p>Not thread-safe on purpose: the simulation is single-threaded (decision 7).
 */
public final class VirtualClock implements TimeProvider {

    private final Instant start;
    private Instant now;

    public VirtualClock(Instant start) {
        this.start = start;
        this.now = start;
    }

    @Override
    public Instant now() {
        return now;
    }

    /** The moment the simulation began. */
    public Instant start() {
        return start;
    }

    /** Virtual time passed since the start. */
    public Duration elapsed() {
        return Duration.between(start, now);
    }

    /** Moves the clock forward. Time never goes backwards. */
    void advanceTo(Instant t) {
        if (t.isBefore(now)) {
            throw new IllegalArgumentException("virtual time cannot go backwards: " + t + " < " + now);
        }
        now = t;
    }
}
