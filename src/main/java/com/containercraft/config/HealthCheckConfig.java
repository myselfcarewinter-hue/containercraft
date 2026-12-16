package com.containercraft.config;

import java.time.Duration;
import java.util.Locale;

/**
 * How to decide whether a running instance is healthy (Phase 3; risk B8 asked for a definition).
 *
 * <ul>
 *   <li>{@code alive} (default): healthy while the process is alive. Crashes are already detected
 *       by the exit callback, so this mostly confirms the handle agrees.</li>
 *   <li>{@code tcp:PORT}: healthy while something accepts TCP connections on
 *       {@code 127.0.0.1:PORT}. Catches a process that is still alive but hung.</li>
 * </ul>
 *
 * @param type             check type
 * @param port             TCP port (TCP only, otherwise 0)
 * @param initialDelay     no checks this soon after a start (lets the program open its port)
 * @param failureThreshold failed checks in a row before RUNNING becomes UNHEALTHY; the same number
 *                         again while UNHEALTHY ends the instance so the restart strategy takes over
 */
public record HealthCheckConfig(Type type, int port, Duration initialDelay, int failureThreshold) {

    public enum Type { ALIVE, TCP }

    public static final HealthCheckConfig ALIVE = new HealthCheckConfig(Type.ALIVE, 0, Duration.ZERO, 1);

    public HealthCheckConfig {
        if (type == null) {
            throw new IllegalArgumentException("health check type is required");
        }
        if (type == Type.TCP && (port < 1 || port > 65535)) {
            throw new IllegalArgumentException("tcp health check needs a port 1-65535, got " + port);
        }
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("failureThreshold must be >= 1");
        }
        if (initialDelay == null || initialDelay.isNegative()) {
            throw new IllegalArgumentException("initialDelay must be zero or positive");
        }
    }

    /** TCP check with the defaults: first check after 3 s, UNHEALTHY after 3 failures in a row. */
    public static HealthCheckConfig tcp(int port) {
        return new HealthCheckConfig(Type.TCP, port, Duration.ofSeconds(3), 3);
    }

    /**
     * Parses {@code alive} or {@code tcp:8080}.
     *
     * @throws IllegalArgumentException for anything else
     */
    public static HealthCheckConfig parse(String spec) {
        if (spec == null || spec.isBlank() || spec.trim().equalsIgnoreCase("alive")) {
            return ALIVE;
        }
        String s = spec.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("tcp:")) {
            try {
                return tcp(Integer.parseInt(s.substring(4)));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bad port in health check '" + spec + "'");
            }
        }
        throw new IllegalArgumentException("unknown health check '" + spec + "' (use alive or tcp:<port>)");
    }

    /** Inverse of {@link #parse}: {@code alive} or {@code tcp:8080}. */
    public String spec() {
        return type == Type.ALIVE ? "alive" : "tcp:" + port;
    }
}
