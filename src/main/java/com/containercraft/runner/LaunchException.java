package com.containercraft.runner;

/**
 * The runner could not start a workload, for example because the executable does not exist,
 * is not executable, or the working directory is missing.
 *
 * <p>It is a <em>checked</em> exception on purpose: a failed launch is an expected, recoverable
 * situation (the recovery engine will treat it like a startup failure), so callers must handle it.
 */
public class LaunchException extends Exception {

    private static final long serialVersionUID = 1L;

    public LaunchException(String message, Throwable cause) {
        super(message, cause);
    }

    public LaunchException(String message) {
        super(message);
    }
}
