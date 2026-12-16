package com.containercraft.runner;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Point-in-time, <b>OS-reported</b> information about a real process (from
 * {@link ProcessHandle.Info}). Every field except pid/alive is optional because operating systems
 * differ in what they expose, and access may be denied.
 *
 * <p>Note what is <em>not</em> here: current memory usage and CPU percentage. The portable Java
 * API does not provide them. {@code totalCpu} is cumulative CPU time, not a live percentage.
 */
public record ProcessSnapshot(long pid,
                              boolean alive,
                              Optional<String> command,
                              Optional<Instant> startInstant,
                              Optional<Duration> totalCpu,
                              Optional<String> user) {

    static ProcessSnapshot of(ProcessHandle handle) {
        ProcessHandle.Info info = handle.info();
        return new ProcessSnapshot(handle.pid(), handle.isAlive(),
                info.command(), info.startInstant(), info.totalCpuDuration(), info.user());
    }
}
