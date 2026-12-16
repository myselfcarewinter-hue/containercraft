package com.containercraft.recovery;

import com.containercraft.runner.ExitInfo;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Stops hammering an application that keeps failing.
 *
 * <pre>
 *   CLOSED ──(threshold failures within window)──► OPEN ──(cooldown over, retry starts)──► HALF_OPEN
 *     ▲                                             ▲                                       │
 *     └────────────(trial run was stable)───────────┼────────────(trial run failed)─────────┘
 * </pre>
 * <ul>
 *   <li><b>CLOSED</b>: normal operation; restart after a short fixed delay; failures are counted in a
 *       sliding time window.</li>
 *   <li><b>OPEN</b>: restarts are blocked; the decision is WAIT until the cooldown is over (the
 *       instance shows CRASH_LOOP meanwhile).</li>
 *   <li><b>HALF_OPEN</b>: one trial run. If it stays up for the stability window ({@code reset}) the
 *       breaker closes again; if it fails sooner, the breaker opens again.</li>
 * </ul>
 * {@code maxOpen > 0} makes the breaker give up after opening that many times in a row
 * (0 = keep retrying after every cooldown).
 *
 * <p>The trial run's outcome is judged when that run ends, from its uptime, so a healthy trial run
 * shows HALF_OPEN in {@code status} until its next exit. This keeps the strategy free of timers.
 */
public final class CircuitBreaker implements RestartStrategy {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int threshold;
    private final Duration window;
    private final Duration cooldown;
    private final Duration delay;
    private final Duration stableAfter;
    private final int maxOpen;

    private State state = State.CLOSED;
    private final Deque<Instant> recentFailures = new ArrayDeque<>();
    private Instant openUntil;
    private int consecutiveOpens;

    public CircuitBreaker(int threshold, Duration window, Duration cooldown, Duration delay,
                          Duration stableAfter, int maxOpen) {
        if (threshold < 1) {
            throw new IllegalArgumentException("threshold must be >= 1");
        }
        if (window.isNegative() || cooldown.isNegative() || delay.isNegative() || stableAfter.isNegative()) {
            throw new IllegalArgumentException("durations must be >= 0");
        }
        if (maxOpen < 0) {
            throw new IllegalArgumentException("maxOpen must be >= 0 (0 = unlimited)");
        }
        this.threshold = threshold;
        this.window = window;
        this.cooldown = cooldown;
        this.delay = delay;
        this.stableAfter = stableAfter;
        this.maxOpen = maxOpen;
    }

    @Override
    public String name() {
        return "circuit-breaker";
    }

    @Override
    public String spec() {
        return "circuit-breaker:threshold=" + threshold + ",window=" + Durations.format(window)
                + ",cooldown=" + Durations.format(cooldown) + ",delay=" + Durations.format(delay)
                + ",reset=" + Durations.format(stableAfter) + ",maxOpen=" + maxOpen;
    }

    @Override
    public RestartDecision decide(ExitInfo exit, Instant now) {
        boolean stableRun = exit.uptime().compareTo(stableAfter) >= 0;
        if (state == State.HALF_OPEN) {
            if (!stableRun) {
                return open(now, "trial run failed after " + Durations.format(exit.uptime()));
            }
            close();                                           // trial run was fine; count this exit below
        }
        if (state == State.OPEN) {
            // Cannot normally happen (no process runs while OPEN); keep waiting to be safe.
            return new RestartDecision.Wait(openUntil, "circuit OPEN");
        }
        if (stableRun) {
            recentFailures.clear();
            consecutiveOpens = 0;
        }
        recentFailures.addLast(now);
        while (!recentFailures.isEmpty() && recentFailures.peekFirst().isBefore(now.minus(window))) {
            recentFailures.removeFirst();
        }
        if (recentFailures.size() >= threshold) {
            return open(now, recentFailures.size() + " failures within " + Durations.format(window));
        }
        return new RestartDecision.Restart(delay,
                "circuit CLOSED (" + recentFailures.size() + "/" + threshold + " failures in window)");
    }

    private RestartDecision open(Instant now, String why) {
        consecutiveOpens++;
        state = State.OPEN;
        recentFailures.clear();
        if (maxOpen > 0 && consecutiveOpens > maxOpen) {
            openUntil = null;
            return new RestartDecision.GiveUp("circuit opened " + consecutiveOpens + " times in a row: " + why);
        }
        openUntil = now.plus(cooldown);
        return new RestartDecision.Wait(openUntil, "circuit OPEN for " + Durations.format(cooldown) + ": " + why);
    }

    private void close() {
        state = State.CLOSED;
        recentFailures.clear();
        consecutiveOpens = 0;
        openUntil = null;
    }

    @Override
    public void onRestart(Instant now) {
        if (state == State.OPEN) {
            state = State.HALF_OPEN;
        }
    }

    public State state() {
        return state;
    }

    @Override
    public String stateSummary() {
        return state.toString();
    }
}
