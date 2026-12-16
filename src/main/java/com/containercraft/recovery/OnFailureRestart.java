package com.containercraft.recovery;

import com.containercraft.runner.ExitInfo;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.time.Instant;

/**
 * Restarts only when the process ended with a failure status (exit code not 0, or the launch
 * failed). A clean exit (code 0) is final: the instance stays EXITED. Suits batch jobs.
 */
public final class OnFailureRestart implements RestartStrategy {

    private final Duration delay;

    public OnFailureRestart(Duration delay) {
        if (delay.isNegative()) {
            throw new IllegalArgumentException("delay must be >= 0");
        }
        this.delay = delay;
    }

    @Override
    public String name() {
        return "on-failure";
    }

    @Override
    public String spec() {
        return "on-failure:delay=" + Durations.format(delay);
    }

    @Override
    public RestartDecision decide(ExitInfo exit, Instant now) {
        if (exit.isFailure()) {
            return new RestartDecision.Restart(delay, "exit code " + exit.exitCode() + " is a failure");
        }
        return new RestartDecision.NoRestart("exited normally with code 0");
    }
}
