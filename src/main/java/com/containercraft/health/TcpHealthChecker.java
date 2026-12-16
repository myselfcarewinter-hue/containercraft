package com.containercraft.health;

import com.containercraft.config.HealthCheckConfig;
import com.containercraft.runner.RunHandle;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;

/**
 * Healthy if a TCP connection to {@code 127.0.0.1:port} succeeds within the timeout. Detects a
 * process that is alive but no longer accepts connections (hung). It only opens and closes a
 * connection; it does not speak any protocol (no HTTP request).
 */
public final class TcpHealthChecker implements HealthChecker {

    private final Duration timeout;

    public TcpHealthChecker(Duration timeout) {
        this.timeout = timeout;
    }

    @Override
    public boolean isHealthy(RunHandle handle, HealthCheckConfig config) {
        if (!handle.isAlive()) {
            return false;
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", config.port()), (int) timeout.toMillis());
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
