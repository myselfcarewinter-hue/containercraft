package com.containercraft.lifecycle;

import java.time.Instant;

/**
 * One recorded lifecycle transition. Immutable.
 *
 * @param from   state before the change
 * @param to     state after the change
 * @param at     when it happened (from the injected {@code TimeProvider})
 * @param reason short human-readable cause, e.g. "exit code 3" or "manual stop"
 */
public record StateChange(LifecycleState from, LifecycleState to, Instant at, String reason) {
}
