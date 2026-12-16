package com.containercraft.recovery;

import com.containercraft.runner.ExitInfo;

import java.time.Instant;

/**
 * Strategy pattern (spec Module D): decides what to do when an instance ends unexpectedly.
 *
 * <p>Each instance gets its <em>own</em> strategy object, created by {@link StrategyFactory},
 * because some strategies remember things (attempt counter, circuit state). They are not
 * thread-safe on their own: {@link RecoveryManager} only calls them while holding the instance lock.
 *
 * <p>Strategies never read a clock. The caller passes {@code now}, so the same object works on the
 * real clock and on the simulator's virtual clock (Phase 4), and tests can choose any time.
 */
public interface RestartStrategy {

    /** Short name: {@code always}, {@code on-failure}, {@code backoff}, {@code circuit-breaker}. */
    String name();

    /** Full spec with every parameter, e.g. {@code backoff:initial=1s,max=30s,...}; the factory can parse it. */
    String spec();

    /**
     * Called once per unexpected end of a run (crash, clean exit, failed launch). A requested stop
     * never reaches a strategy.
     */
    RestartDecision decide(ExitInfo exit, Instant now);

    /** Called when a restart is actually carried out (lets the circuit breaker move OPEN to HALF_OPEN). */
    default void onRestart(Instant now) {
    }

    /** Short internal state for {@code status}, e.g. "attempt 3/5" or "OPEN". Empty if none. */
    default String stateSummary() {
        return "";
    }
}
