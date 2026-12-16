package com.containercraft.health;

import com.containercraft.config.HealthCheckConfig;
import com.containercraft.runner.RunHandle;

/** Healthy while the process is alive. */
public final class AliveHealthChecker implements HealthChecker {

    @Override
    public boolean isHealthy(RunHandle handle, HealthCheckConfig config) {
        return handle.isAlive();
    }
}
