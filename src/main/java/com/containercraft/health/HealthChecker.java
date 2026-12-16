package com.containercraft.health;

import com.containercraft.config.HealthCheckConfig;
import com.containercraft.runner.RunHandle;

import java.time.Duration;

/**
 * Abstraction (spec OOP list): decides whether one running instance is healthy right now.
 * Implementations: {@link AliveHealthChecker}, {@link TcpHealthChecker}.
 */
public interface HealthChecker {

    boolean isHealthy(RunHandle handle, HealthCheckConfig config);

    /** Picks the checker for the configured type (a tiny factory). */
    static HealthChecker forType(HealthCheckConfig.Type type) {
        return switch (type) {
            case ALIVE -> new AliveHealthChecker();
            case TCP -> new TcpHealthChecker(Duration.ofMillis(500));
        };
    }
}
