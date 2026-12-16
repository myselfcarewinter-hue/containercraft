package com.containercraft.runner;

/**
 * Which execution mechanism produced a {@link RunHandle}. Reports and the dashboard use this to
 * label data honestly: OS_PROCESS values are real observations, SIMULATED values are model estimates.
 */
public enum RunnerKind {
    OS_PROCESS,
    SIMULATED
}
