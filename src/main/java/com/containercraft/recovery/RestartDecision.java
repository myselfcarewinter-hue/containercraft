package com.containercraft.recovery;

import java.time.Duration;
import java.time.Instant;

/**
 * What a {@link RestartStrategy} wants to happen after an instance ended unexpectedly (decision 5 /
 * A5). The strategy decides; {@link RecoveryManager} carries it out; the lifecycle records it:
 *
 * <ul>
 *   <li>{@link Restart}: BACKOFF now, RESTARTING after {@code delay}.</li>
 *   <li>{@link Wait}: CRASH_LOOP now, retried automatically at {@code until} (circuit breaker OPEN).</li>
 *   <li>{@link GiveUp}: CRASH_LOOP, no automatic retry. Only a manual start/restart helps.</li>
 *   <li>{@link NoRestart}: stays as it is (on-failure after a clean exit). Needed so "finished
 *       normally" is not reported as giving up.</li>
 * </ul>
 * A sealed interface lets the compiler check that every {@code switch} handles all four.
 */
public sealed interface RestartDecision {

    String reason();

    record Restart(Duration delay, String reason) implements RestartDecision { }

    record Wait(Instant until, String reason) implements RestartDecision { }

    record GiveUp(String reason) implements RestartDecision { }

    record NoRestart(String reason) implements RestartDecision { }
}
