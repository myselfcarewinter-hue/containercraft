package com.containercraft.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * A process identity that survives PID reuse: <b>PID + OS-reported start time</b>.
 *
 * <p>Operating systems recycle PIDs. If ContainerCraft saved "payment-service runs as PID 4242",
 * crashed, and later read that record back, PID 4242 might now belong to a completely different
 * program. Killing it would violate the "never kill arbitrary processes" rule. Comparing the start
 * time as well makes an accidental match practically impossible.
 *
 * <p>If the OS does not report a start time ({@code startInstant == null}), the identity is
 * treated as <em>unverifiable</em>: {@link #matches} returns {@code false}. We choose the safe
 * failure mode — "not ours, don't touch it" — over the risky one.
 *
 * @param pid          operating-system process id
 * @param startInstant OS-reported start time, or {@code null} if the platform did not provide it
 */
public record ProcessIdentity(long pid, Instant startInstant) {

    public ProcessIdentity {
        if (pid <= 0) {
            throw new IllegalArgumentException("pid must be > 0, was " + pid);
        }
    }

    /** Captures the identity of a live process handle. */
    public static ProcessIdentity of(ProcessHandle handle) {
        Objects.requireNonNull(handle, "handle");
        return new ProcessIdentity(handle.pid(), handle.info().startInstant().orElse(null));
    }

    public boolean isVerifiable() {
        return startInstant != null;
    }

    /** True only if {@code handle} has the same PID <em>and</em> the same start time. */
    public boolean matches(ProcessHandle handle) {
        if (handle == null || handle.pid() != pid || startInstant == null) {
            return false;
        }
        return handle.info().startInstant().map(startInstant::equals).orElse(false);
    }

    /**
     * Looks up the live process this identity refers to.
     *
     * @return the handle if a process with this PID is alive <em>and</em> its start time matches;
     *         empty if it has exited, the PID was reused, or identity cannot be verified
     */
    public Optional<ProcessHandle> findLive() {
        return ProcessHandle.of(pid)
                .filter(ProcessHandle::isAlive)
                .filter(this::matches);
    }
}
