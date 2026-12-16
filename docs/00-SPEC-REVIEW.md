# Specification Review: Contradictions, Risks and Decisions

This review was done before writing any code. Each item states the problem, why it matters, and
the decision taken. Decisions marked **(confirm)** are ones you should agree with before Phase 2.

---

## A. Architectural contradictions

### A1. One-shot CLI commands vs. a supervisor that must keep running  ⚠ biggest issue
The spec lists commands like `containercraft deploy`, then later `containercraft list`,
`containercraft status`. If each command is a separate `java -jar ...` run, the JVM that launched
the process **exits right after `deploy`**. Nobody is left to notice a crash, so there is nothing to
restart and no reconciliation loop. Supervision requires a long-lived process.

**Options**
1. **Interactive shell** (`containercraft shell`): one JVM stays alive; the user types
   `deploy`, `list`, `status`, `chaos run` inside it. Simple, no networking.
2. **Daemon + client**: `containercraft daemon` runs in the background; other commands talk to it
   over a local socket. Realistic (like PM2) but adds a protocol, a port, and security concerns.

**Decision (confirm):** Option 1 as the main mode, plus *offline* one-shot commands that only read
files (`incidents`, `incident replay`, `compare`, `recommend`, `report`). A daemon is an optional
stretch goal for week 8. This keeps the CLI requirement and stays achievable.

### A2. Event log vs. "repositories" — two sources of truth
Section 12 asks for event sourcing (state rebuilt from events). Section 21 also asks for separate
files for workloads, process records and incidents. If both are written independently they can
disagree after a crash.

**Decision:** the **append-only event log is the source of truth** for lifecycle and incident
data. Process records and incidents are *projections* rebuilt from events (and may be cached as
snapshots for speed). Workload *configurations* (desired state) are user input, not events, so they
live in their own file. This also makes the "event sourcing vs. logging" distinction concrete for
the report.

### A3. Scheduler in the real-process data flow
Section 23 step 5 says the scheduler picks an execution target for every workload. But real
processes all run on one machine, and Java cannot measure or enforce per-process CPU/memory.

**Decision:** in real mode there is a single logical node `local`; the scheduler is meaningful only
for simulated nodes. The `Scheduler` interface is still used in both, so the design stays uniform.

### A4. State pattern vs. a simple transition table
Ten states as ten classes would be heavy and mostly empty.

**Decision:** a `LifecycleState` enum plus an `EnumMap` transition table in `StateMachine`. The spec
explicitly allows this ("do not create unnecessary classes"). We will explain in the report why the
classic State pattern was judged unnecessary here — that justification is itself good OOP reasoning.

### A5. Overlap: ExponentialBackoff "max attempts", CircuitBreaker, and CRASH_LOOP
Three mechanisms could all decide "stop restarting".

**Decision:** strategies return a `RestartDecision` (RESTART after a delay / WAIT until a time /
GIVE_UP). The strategy decides; the lifecycle only *records* it. `GIVE_UP` → `CRASH_LOOP`. The crash-
loop *frequency* metric is then just a count of entries into that state, the same for every strategy.

### A6. "Unexpected termination" and exit codes
`AlwaysRestart` restarts on *unexpected* termination; `OnFailureRestart` only on a *failure status*.
But a process that ContainerCraft itself stops reports 143 (SIGTERM) or 137 (SIGKILL) on Unix, and
usually 1 on Windows — exactly like a crash.

**Decision (already implemented in Phase 1):** the runner records `stopRequested` *before* it signals
the process. `ExitInfo.isFailure()` = not requested AND exit code ≠ 0. Recovery must check the flag
first. This is the basis for constraints 7 and 9.

---

## B. Implementation risks

| # | Risk | Impact | Mitigation |
|---|------|--------|------------|
| B1 | **Replay fidelity.** A real crash has no recorded "cause"; we only see *when* it died. Under a different policy, restarts happen at different times, so "replay the same failure" is ambiguous. | High — this is the headline feature | Extract a **failure model** from the incident: e.g. "each start survives ~*u* seconds; the fault lasts *T* seconds; after that the app is stable." Every strategy is replayed against that same model and seed. Document it as an explicit assumption. |
| B2 | **Determinism.** Using real threads and `sleep` makes simulations non-repeatable and slow. | High | Simulator = single-threaded discrete-event loop on a virtual clock (`TimeProvider`). No `ScheduledExecutorService` inside simulation. This also meets "no thread per workload". |
| B3 | **Orphaned child processes.** If the JVM dies, children keep running on Linux/macOS. | Medium | Shutdown hook (done in Phase 1). Phase 2 saves `ProcessIdentity` (PID + start time) so a restarted ContainerCraft can find or safely ignore old processes. |
| B4 | **PID reuse.** | Medium | `ProcessIdentity` (done in Phase 1). Unverifiable identity ⇒ treat as "not ours". |
| B5 | **Exit-callback races** (stop vs. crash vs. reconcile at the same moment). | High | Flag-before-signal (done). Phase 2: per-workload lock or single-threaded "control loop" executor so lifecycle changes for one workload never interleave. |
| B6 | **Interrupted event-log writes.** | Medium | JSON Lines with a sequence number and CRC32 per line; on startup, a truncated or corrupt final line is cut off. Defined in Phase 6. |
| B7 | **OS differences.** Windows has no SIGTERM (`destroy()` is forceful), `python` vs `python3`, `.exe` suffixes. | Medium | Tests use a Java test app (portable). Document differences; demo commands given per OS. |
| B8 | **Health checks undefined.** `UNHEALTHY` needs a definition. | Low–Med | Phase 3: `HealthChecker` with two simple implementations — process-alive and optional TCP-port check. |
| B9 | **Comparing replay to the original.** Real timings have jitter. | Low | Compare with tolerances (e.g. restart count equal, downtime within ±X%). |
| B10 | **Scope.** 14 modules in 8 weeks. | High | Core first (A–K + CLI). JavaFX only if weeks 1–7 are green. Daemon mode optional. |

---

## C. Definitions we must fix early (needed by Phase 3/7)
- **Downtime**: time during which *running healthy instances < desired instances*, per workload.
- **MTTR**: mean over incidents of (time service restored − time failure detected).
- **Wasted restart** (proposed): a restart whose instance fails again within the *stability window*
  (default 30 s, configurable) without ever being healthy for that window.
- **Recovery success**: incident ends with service restored within the *recovery window*
  (default 5 min) and stays stable for one stability window.

These will be finalized in Phase 3 and kept identical for real and simulated runs.
