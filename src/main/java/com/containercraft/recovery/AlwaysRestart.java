package com.containercraft.recovery;

import com.containercraft.runner.ExitInfo;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.time.Instant;

/**
 * Restarts after every unexpected end, whatever the exit code (even 0), after a fixed delay.
 * Never gives up. Simple, but it hammers an application that cannot start (the experiments in
 * Phase 7 measure exactly that as "wasted restarts").
 */
public final class AlwaysRestart implements RestartStrategy {

    private final Duration delay;

    public AlwaysRestart(Duration delay) {
        if (delay.isNegative()) {
            throw new IllegalArgumentException("delay must be >= 0");
        }
        this.delay = delay;
    }

    @Override
    public String name() {
        return "always";
    }

    @Override
    public String spec() {
        return "always:delay=" + Durations.format(delay);
    }

    @Override
    public RestartDecision decide(ExitInfo exit, Instant now) {
        return new RestartDecision.Restart(delay, "always restart (exit code " + exit.exitCode() + ")");
    }
}
