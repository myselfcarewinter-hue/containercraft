package com.containercraft.chaos;

import java.time.Duration;

/**
 * Record of one thing the injector actually did (or tried to do), with its virtual time since the
 * simulation start. Phase 6 turns these into events of the event log.
 *
 * @param at       virtual time since start
 * @param scenario scenario type, e.g. {@code random-crash}
 * @param target   instance, workload or node affected
 * @param detail   what happened, e.g. "killed" or "no running instance, nothing done"
 */
public record ChaosInjection(Duration at, String scenario, String target, String detail) {
}
