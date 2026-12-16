package com.containercraft.recovery;

import com.containercraft.runner.ExitInfo;
import com.containercraft.util.Durations;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Restarts with a growing delay: initial, initial*m, initial*m^2, ... capped at {@code maxDelay}.
 * With the defaults: 1s, 2s, 4s, 8s, 16s, 30s, 30s ...
 *
 * <ul>
 *   <li><b>Maximum attempts:</b> after {@code maxAttempts} restarts in a row without a stable run
 *       the strategy gives up (instance goes to CRASH_LOOP). 0 means never give up.</li>
 *   <li><b>Reset rule:</b> if the run that just ended stayed up for at least {@code resetAfter}
 *       (the stability window), it counts as a healthy run, so the attempt counter starts from 0
 *       again. A service that crashes once a day therefore always restarts after 1 s, not 30 s.</li>
 * </ul>
 */
public final class ExponentialBackoff implements RestartStrategy {

    private final Duration initialDelay;
    private final Duration maxDelay;
    private final double multiplier;
    private final int maxAttempts;
    private final Duration resetAfter;

    private int attempts;                                      // restarts since the last stable run

    public ExponentialBackoff(Duration initialDelay, Duration maxDelay, double multiplier,
                              int maxAttempts, Duration resetAfter) {
        if (initialDelay.isNegative() || maxDelay.compareTo(initialDelay) < 0) {
            throw new IllegalArgumentException("need 0 <= initial <= max delay");
        }
        if (multiplier < 1.0) {
            throw new IllegalArgumentException("multiplier must be >= 1");
        }
        if (maxAttempts < 0) {
            throw new IllegalArgumentException("attempts must be >= 0 (0 = unlimited)");
        }
        if (resetAfter.isNegative()) {
            throw new IllegalArgumentException("reset must be >= 0");
        }
        this.initialDelay = initialDelay;
        this.maxDelay = maxDelay;
        this.multiplier = multiplier;
        this.maxAttempts = maxAttempts;
        this.resetAfter = resetAfter;
    }

    @Override
    public String name() {
        return "backoff";
    }

    @Override
    public String spec() {
        String m = multiplier == Math.floor(multiplier)
                ? String.valueOf((long) multiplier) : String.format(Locale.ROOT, "%s", multiplier);
        return "backoff:initial=" + Durations.format(initialDelay) + ",max=" + Durations.format(maxDelay)
                + ",multiplier=" + m + ",attempts=" + maxAttempts + ",reset=" + Durations.format(resetAfter);
    }

    /** Delay before restart number {@code attempt} (1-based). Public so tests can check the sequence. */
    public Duration delayFor(int attempt) {
        double ms = initialDelay.toMillis() * Math.pow(multiplier, attempt - 1);
        return Duration.ofMillis((long) Math.min(ms, maxDelay.toMillis()));
    }

    @Override
    public RestartDecision decide(ExitInfo exit, Instant now) {
        if (exit.uptime().compareTo(resetAfter) >= 0) {
            attempts = 0;                                      // the run was stable: start over
        }
        if (maxAttempts > 0 && attempts >= maxAttempts) {
            return new RestartDecision.GiveUp("gave up after " + attempts + " restarts without a stable run");
        }
        attempts++;
        Duration d = delayFor(attempts);
        return new RestartDecision.Restart(d, "backoff attempt " + attempts
                + (maxAttempts > 0 ? "/" + maxAttempts : "") + ", delay " + Durations.format(d));
    }

    public int attempts() {
        return attempts;
    }

    @Override
    public String stateSummary() {
        return "attempt " + attempts + (maxAttempts > 0 ? "/" + maxAttempts : "");
    }
}
