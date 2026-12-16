# Phase 3 — Restart Strategies, Recovery, Health Checks and Reconciliation

## A. Objective

Make ContainerCraft *self-healing* for real OS processes:

- When an instance crashes, a **restart strategy** decides what to do: restart after a delay, wait,
  or give up. Four strategies are interchangeable at runtime (Strategy pattern):
  `always`, `on-failure`, `backoff` (exponential backoff), `circuit-breaker`.
- A **RecoveryManager** carries out those decisions safely. It never restarts a workload the user
  stopped, and a manual stop or restart always wins over a scheduled automatic restart.
- A **HealthMonitor** checks running instances periodically: `alive` (the default) or `tcp:PORT`. An
  instance that fails its checks becomes UNHEALTHY. If it keeps failing, it is ended and handled
  like a crash.
- A **ReconciliationEngine** (Kubernetes-style desired-state loop) keeps the number of instances
  equal to the desired count, without creating duplicates of instances that are being recovered.
- New shell features:
  - `deploy ... --strategy S --health H`
  - `set-strategy <name> <S>` (the user approves a policy change)
  - `reconcile`
  - `status` shows restarts, strategy state and the time of the next retry.

Out of scope (later phases): simulation and the virtual clock (Phase 4), chaos and metrics (Phase 5),
the event log and incidents (Phase 6), and recommendations (Phase 7).

## B. Architecture

```
            CLI thread                 process-exit threads              control thread ("cc-control")
   ┌──────────────────────┐       ┌──────────────────────┐       ┌───────────────────────────────────┐
   │ CLIApplication       │       │ RunHandle.onExit()   │       │ RealTaskScheduler (1 thread)       │
   │  -> Orchestration-   │       │  -> ProcessManager.  │       │  ├─ RecoveryManager.handle…()      │
   │     Service          │       │     onExit           │       │  ├─ scheduled relaunch (BACKOFF)   │
   │  (holds Workload     │       │  RUNNING -> FAILED   │──────>│  ├─ HealthMonitor.checkAll  (2 s)  │
   │   lock for changes)  │       │  (listener event)    │ hand  │  └─ ReconciliationEngine    (5 s)  │
   └──────────┬───────────┘       └──────────────────────┘  off  └──────────────┬────────────────────┘
              │                                                                 │
              └───────────────> ProcessManager (launch / relaunch / stop / kill) <┘
                                 every change under synchronized(instance)
```

**Event-driven recovery:**

1. The process exits, and `ProcessManager.onExit` moves the instance to FAILED (or EXITED).
2. The listener `RecoveryManager.onStateChanged` sees this and hands the work to the control thread
   (it never blocks the exit thread).
3. On the control thread, under the instance lock, it re-checks the run generation, the state and the
   workload's stopped flag. It then asks the instance's strategy for a `RestartDecision`.

| Decision | Lifecycle | What happens next |
|---|---|---|
| `Restart(delay)` | FAILED → BACKOFF | after `delay`: `ProcessManager.relaunch` → RESTARTING → RUNNING |
| `Wait(until)` | FAILED → CRASH_LOOP | at `until`: relaunch (circuit breaker trial run) |
| `GiveUp` | FAILED → CRASH_LOOP | stays there until the user runs `restart` or `start` |
| `NoRestart` | stays EXITED | (clean exit under `on-failure`) |

`relaunch` only acts if the instance is **still** in BACKOFF/CRASH_LOOP **and** in the same generation
the restart was scheduled for. A manual `stop` cancels the pending task, and the lifecycle table
forbids STOPPED → RESTARTING. That gives three independent guards behind "never auto-restart a
manually stopped workload".

**Health monitoring (every 2 s on the control thread):**

| Situation | Result |
|---|---|
| `failureThreshold` failures in a row | RUNNING → UNHEALTHY |
| A passing check | UNHEALTHY → RUNNING |
| `2 × failureThreshold` failures in a row | `ProcessManager.kill` ends the process *without* `stopRequested`. The exit becomes FAILED with "health check failed …" in the reason, and the restart strategy takes over. |

The check itself (a TCP connect, up to 500 ms) runs *outside* the instance lock.

**Reconciliation (every 5 s on the control thread, or the `reconcile` command):**

- "Accounted for" = every slot that is **not** STOPPED: running, unhealthy, FAILED, BACKOFF,
  RESTARTING, CRASH_LOOP, EXITED. So reconciliation never creates a replacement for an instance
  that recovery is handling, and never overrides a strategy's decision to give up.
- Missing slots → reuse STOPPED slots first (`START_EXISTING`), then `CREATE` new ones.
- Extra slots → `REMOVE`, highest number first.
- Stopped workloads are skipped. Removed workloads are no longer in the registry.
- **No races:** the reconciler only proceeds with `tryLock()` on the workload lock. User actions
  that add, start or remove slots (`deploy`, `start`, `stop`, `restart`, `scale`, `set-strategy`,
  `remove`) hold that lock. If the user is changing a workload, the pass skips it and the next pass
  catches up.

### Strategy reference

| Spec | Behaviour |
|---|---|
| `always[:delay=1s]` | Restart after every exit, even a clean one. |
| `on-failure[:delay=1s]` | Restart only after a non-zero exit; a clean exit stays EXITED. |
| `backoff[:initial=1s,max=30s,multiplier=2,attempts=5,reset=30s]` | Delays 1, 2, 4, 8 … s, capped at `max`. After `attempts` restarts without a stable run (`attempts=0` means no limit), it gives up into CRASH_LOOP. A run that lasted at least `reset` resets the counter. |
| `circuit-breaker[:threshold=3,window=60s,cooldown=30s,delay=1s,reset=30s,maxOpen=0]` | Breaker is CLOSED: restart after `delay`. `threshold` failures within `window` open it: CRASH_LOOP for `cooldown`. After the cooldown it goes HALF_OPEN for one trial run. If the trial runs for at least `reset`, the breaker closes; if it fails sooner, it opens again. `maxOpen>0` gives up after that many openings in a row. |

Durations: `500ms`, `2s`, `1.5s`, `5m`, `1h`; a bare number means seconds.

### Design decisions taken in this phase

1. **One strategy object per instance**, created lazily from the workload's spec string by
   `StrategyFactory` (Factory pattern). Strategies keep state (attempt counter, circuit state). A
   manual start or `set-strategy` resets that state.
2. **Strategies are pure.** `decide(ExitInfo, Instant now)` gets the time passed in; there is no
   sleeping or scheduling inside a strategy. That makes them unit-testable, and Phase 4 can reuse
   them unchanged on a virtual clock.
3. **`TaskScheduler` abstraction.** Real mode uses `RealTaskScheduler` (one daemon thread). Tests use
   `ManualScheduler` (virtual time). The Phase 4 simulator will implement the same interface.
4. **A launch failure counts as a failure** (synthetic `ExitInfo` with code −1 and zero uptime), so
   strategies also handle "program not found" with backoff instead of looping fast.
5. **A health-check kill is a failure, not a stop:** `RunHandle.kill()` deliberately does *not* set
   `stopRequested`. A user stop still uses `stop()`, which does set it (decision 6 unchanged).
6. **Strategy memory is not persisted.** After ContainerCraft restarts, every strategy starts fresh.
   This is documented as a limitation. The restart *count* is persisted in the process records.

## C. Class responsibilities

**New classes**

| Class | Package | Responsibility |
|---|---|---|
| `RestartDecision` | recovery | Sealed result type: `Restart(delay)`, `Wait(until)`, `GiveUp`, `NoRestart`, each with a reason. |
| `RestartStrategy` | recovery | Interface: `name()`, `spec()`, `decide(exit, now)`, `onRestart(now)`, `stateSummary()`. |
| `AlwaysRestart`, `OnFailureRestart` | recovery | The two simple strategies. |
| `ExponentialBackoff` | recovery | Growing delays, an attempt limit and a reset after a stable run. |
| `CircuitBreaker` | recovery | CLOSED/OPEN/HALF_OPEN with a sliding failure window. |
| `StrategyFactory` | recovery | Parses spec strings, validates them and creates strategies; clear error messages. |
| `RecoveryManager` | recovery | Listener that turns FAILED/EXITED into decisions and schedules restarts. |
| `HealthCheckConfig` | config | Record: `alive` or `tcp:PORT`, initial delay, failure threshold. |
| `HealthChecker` | health | Interface, plus a factory method `forType`. |
| `AliveHealthChecker`, `TcpHealthChecker` | health | Process alive / TCP connect to `127.0.0.1:PORT` (500 ms timeout). |
| `HealthMonitor` | health | Periodic checks; UNHEALTHY transitions; kill after repeated failures. |
| `ReconciliationEngine` | control | Pure `plan(workload)` plus `reconcileOnce()` with `tryLock`. |
| `TaskScheduler`, `RealTaskScheduler` | util | "Run later / periodically" abstraction and its single-thread implementation. |
| `Durations` | util | Parses and formats `500ms` / `2s` / `1m30s`. |

**Changed classes** (each change was needed for Phase 3; none changes Phase 2 behaviour except
that crashes are now restarted):

| Class | Change and reason |
|---|---|
| `RunHandle`, `OsRunHandle` | Added `kill()`: an abrupt end that is *not* marked as requested, so the health monitor's kill counts as a failure. It kills the process tree, but only for handles ContainerCraft created. |
| `ProcessInstance` | Added the strategy (lazy) and `resetStrategy`; the pending restart task and `nextRetryAt`; `restartCount`; `pendingCause` (the "health check failed" reason); and `healthFailures`. `attach(..., automatic)` counts automatic restarts. |
| `ProcessManager` | New `relaunch` (automatic path BACKOFF/CRASH_LOOP → RESTARTING → RUNNING, generation-checked). A manual `launch` cancels pending restarts and resets the strategy. A launch failure records a synthetic exit. `stop` cancels the pending restart. New `kill`, plus `transition` and `publish` helpers for collaborators (`publish` replaced the private `fire`). |
| `Workload` | Added `lock()` (`ReentrantLock`) for user actions versus reconciliation. |
| `InstanceView` | Added `restarts`, `strategyState` and `nextRetryAt`. |
| `WorkloadConfig` | Added `healthCheck` (default `alive`). |
| `WorkloadSpec`, `ProcessRecord` | Added `healthCheck` and `restarts`. Phase 2 files without these fields still load (tested). |
| `OrchestrationService` | Creates the control thread, RecoveryManager, HealthMonitor and ReconciliationEngine. Validates strategies in `deploy`/`restore`. User actions hold the workload lock. New `setStrategy`, `reconcileNow`, `startSupervision`, `time()`. `close()` stops the control thread *first*, so nothing restarts during shutdown. |
| `CommandParser`, `Command`, `CLIApplication` | `--health`; validated `--strategy`; `set-strategy`; `reconcile`; RESTARTS and STRATEGY columns; HELP updated (the Phase 2 note "stays FAILED" is removed). |
| `ContainerCraft` | Calls `startSupervision(Settings.DEFAULT)`: reconcile every 5 s, health checks every 2 s. |

### Important methods explained

- `RecoveryManager.handleTermination(inst, gen)` runs on the control thread. If the run is old (a
  new generation exists), the state is no longer FAILED/EXITED, or the user stopped the workload, it
  does nothing. Otherwise it asks the strategy and records the decision, all under the instance lock.
  Listeners are notified after the lock is released.
- `ProcessManager.relaunch(w, inst, expectedGen, reason)` is the only way an automatic restart
  happens. It calls `strategy.onRestart(now)`: the circuit breaker uses this to go OPEN → HALF_OPEN.
- `ExponentialBackoff.decide`:
  - if the run lasted at least `reset`, the attempt counter goes back to 0;
  - if attempts ≥ the maximum, it returns `GiveUp`;
  - otherwise it adds one to the counter and returns `Restart(min(initial × multiplier^(n−1), max))`.
- `CircuitBreaker.decide`:
  - **HALF_OPEN:** a stable trial run closes the breaker; a short one opens it again.
  - **CLOSED:** it records the failure in the window. Reaching the threshold opens the breaker
    (`Wait` until the cooldown is over), or returns `GiveUp` after `maxOpen` openings.
- `HealthMonitor.check`:
  - **Phase 1, under the lock:** read the handle and the generation; skip the check during the
    initial delay.
  - **Phase 2, without the lock:** run the check.
  - **Phase 3, under the lock:** re-check the generation, then update the counters and the state.
- `ReconciliationEngine.plan(w)` is a pure function, unit-tested without processes.
  `reconcileOnce()` applies the plan per workload only if `tryLock()` succeeds and the workload is
  still registered.

## D/E. Code and file locations

```
src/main/java/com/containercraft/
  config/HealthCheckConfig.java                  NEW
  config/WorkloadConfig.java                     changed (healthCheck)
  control/OrchestrationService.java              changed (wiring, locks, setStrategy, reconcileNow)
  control/ReconciliationEngine.java              NEW
  health/HealthChecker.java                      NEW
  health/AliveHealthChecker.java                 NEW
  health/TcpHealthChecker.java                   NEW
  health/HealthMonitor.java                      NEW
  recovery/RestartDecision.java                  NEW
  recovery/RestartStrategy.java                  NEW
  recovery/AlwaysRestart.java                    NEW
  recovery/OnFailureRestart.java                 NEW
  recovery/ExponentialBackoff.java               NEW
  recovery/CircuitBreaker.java                   NEW
  recovery/StrategyFactory.java                  NEW
  recovery/RecoveryManager.java                  NEW
  util/TaskScheduler.java                        NEW
  util/RealTaskScheduler.java                    NEW
  util/Durations.java                            NEW
  model/ProcessInstance.java, Workload.java, InstanceView.java      changed
  process/ProcessManager.java                    changed
  runner/RunHandle.java, OsRunHandle.java        changed (kill)
  persistence/WorkloadSpec.java, ProcessRecord.java                  changed
  cli/Command.java, CommandParser.java, CLIApplication.java          changed
  ContainerCraft.java                            changed (startSupervision)
src/test/java/com/containercraft/
  recovery/RestartStrategyTest.java              NEW (14)
  recovery/RecoveryManagerTest.java              NEW (8)
  health/HealthMonitorTest.java                  NEW (5)
  control/ReconciliationEngineTest.java          NEW (6)
  control/RecoveryIntegrationTest.java           NEW (4, real processes)
  util/ManualScheduler.java                      NEW test double (virtual time)
  runner/FakeRunner.java                         NEW test double (fake processes)
  testapps/TestApp.java                          + "serve <port> <ms>" mode (TCP server that hangs)
  cli/CommandParserTest.java (+1), persistence/FileStateStoreTest.java (+1),
  cli/CLIApplicationTest.java, control/OrchestrationServiceTest.java (updated, see I)
samples/hang_server.py                           NEW (TCP server that hangs after N seconds)
samples/phase3-demo.txt                          NEW demo script
```

The code is in those files; each class has Javadoc explaining it in simple English.

## F. Build commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
```

This compiles the code, runs all 144 tests and builds `target\containercraft-0.1.0-SNAPSHOT.jar`.

## G. Test commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=RestartStrategyTest+RecoveryManagerTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=HealthMonitorTest+ReconciliationEngineTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=RecoveryIntegrationTest"
Get-Content samples\phase3-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo3
```

What the tests cover:

- **Strategies:** backoff delays 1/2/4/8/8/8 s; giving up after the maximum attempts; reset after a
  stable run; circuit CLOSED → OPEN → HALF_OPEN → OPEN/CLOSED; failures outside the window are not
  counted; `maxOpen` give-up; factory parsing, round-trip and error messages; durations.
- **Recovery (fake runner, virtual time):** the exact delay before a restart; the full path
  STARTING → RUNNING → FAILED → BACKOFF → RESTARTING → RUNNING; backoff into CRASH_LOOP; a manual
  stop during BACKOFF cancels the restart; a stopped workload is never recovered; an old scheduled
  restart after a manual restart does nothing; a clean exit under on-failure is not restarted; a
  launch failure is retried; the circuit breaker cooldown.
- **Health:** no checks during the initial delay; UNHEALTHY and back to RUNNING; kill and restart
  after repeated failures; the real TCP checker against an open and a closed port; config parsing.
- **Reconcile:** create missing instances; remove extra ones (highest first); BACKOFF counts as
  present (no duplicate recovery); a STOPPED slot is reused; stopped workloads are skipped; a
  workload locked by a user action is skipped and the next pass catches up.
- **Integration (real processes):** a crashing process is restarted twice, then a manual stop ends
  it for good; backoff ends in CRASH_LOOP and reconcile does not fight it; a hung server is
  detected by the TCP check, killed and restarted; `set-strategy` is saved and invalid specs are
  rejected.

## H. Expected output

`clean package`, as run on Windows on 2026-12-09 (real output, shortened to the summary lines):

```
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.cli.CLIApplicationTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.cli.CommandParserTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.config.WorkloadConfigTest
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.control.OrchestrationServiceTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.control.ReconciliationEngineTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.control.RecoveryIntegrationTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.health.HealthMonitorTest
[INFO] Tests run: 29, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.lifecycle.StateMachineTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.model.ProcessIdentityTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.persistence.FileStateStoreTest
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.process.ProcessManagerTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.recovery.RecoveryManagerTest
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.recovery.RestartStrategyTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.runner.OsProcessRunnerTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.util.IdGeneratorTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.util.LogTailTest
[INFO] Tests run: 144, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

Phase 3 demo (`samples/phase3-demo.txt`), real output on Windows. PIDs and milliseconds differ
from run to run. Some table rows are left out here.

```
cc> deploy flaky --strategy backoff:initial=1s,max=4s,attempts=2 -- python samples/flaky.py
[event] flaky-1 PENDING -> STARTING (deploy)
[event] flaky-1 STARTING -> RUNNING (started pid=14108)
cc> sleep 4000
[event] flaky-1 RUNNING -> FAILED (exit code 3 after 2132ms)
[event] flaky-1 FAILED -> BACKOFF (backoff attempt 1/2, delay 1s)
[event] flaky-1 BACKOFF -> RESTARTING (restart by backoff)
[event] flaky-1 RESTARTING -> RUNNING (restarted pid=27268)
cc> status flaky
flaky: 1/1 running, active, strategy=backoff:initial=1s,max=4s,attempts=2, health=alive
  INSTANCE               STATE      PID      RUNS  RESTARTS UPTIME    LAST EXIT  STRATEGY
  flaky-1                RUNNING    27268    2     1        0s        code 3     attempt 1/2
cc> sleep 7000
[event] flaky-1 RUNNING -> FAILED (exit code 3 after 2097ms)
[event] flaky-1 FAILED -> BACKOFF (backoff attempt 2/2, delay 2s)
[event] flaky-1 BACKOFF -> RESTARTING (restart by backoff)
[event] flaky-1 RESTARTING -> RUNNING (restarted pid=3980)
[event] flaky-1 RUNNING -> FAILED (exit code 3 after 2101ms)
[event] flaky-1 FAILED -> CRASH_LOOP (gave up after 2 restarts without a stable run; use 'restart' to try again)
cc> set-strategy flaky always:delay=4s
strategy of flaky is now always:delay=4s (applies from the next failure)
cc> restart flaky
[event] flaky-1 CRASH_LOOP -> STOPPED (manual restart)
[event] flaky-1 STOPPED -> STARTING (manual restart)
[event] flaky-1 STARTING -> RUNNING (started pid=31480)
cc> sleep 3000
[event] flaky-1 RUNNING -> FAILED (exit code 3 after 2148ms)
[event] flaky-1 FAILED -> BACKOFF (always restart (exit code 3))
cc> status flaky
  flaky-1                BACKOFF    31480    4     2        -         code 3     retry in 3s
cc> stop flaky
[event] flaky-1 BACKOFF -> STOPPED (manual stop)
stopped flaky (it will not be restarted automatically; use 'start')
cc> sleep 5000
cc> status flaky
  flaky-1                STOPPED    31480    4     2        -         code 3     -
cc> deploy cb --strategy circuit-breaker:threshold=2,cooldown=5s,delay=500ms -- python samples/flaky.py
cc> deploy api --health tcp:8765 --strategy always:delay=1s -- python samples/hang_server.py 8765 3
cc> sleep 20000
[event] cb-1 RUNNING -> FAILED (exit code 3 after 2176ms)
[event] cb-1 FAILED -> BACKOFF (circuit CLOSED (1/2 failures in window))
[event] cb-1 BACKOFF -> RESTARTING (restart by circuit-breaker)
[event] cb-1 RESTARTING -> RUNNING (restarted pid=17736)
[event] cb-1 RUNNING -> FAILED (exit code 3 after 2131ms)
[event] cb-1 FAILED -> CRASH_LOOP (circuit OPEN for 5s: 2 failures within 1m)
[event] api-1 RUNNING -> UNHEALTHY (health check failed 3x in a row (tcp:8765))
[event] cb-1 CRASH_LOOP -> RESTARTING (restart by circuit-breaker (cooldown over))
[event] cb-1 RESTARTING -> RUNNING (restarted pid=32156)
[event] cb-1 RUNNING -> FAILED (exit code 3 after 2095ms)
[event] cb-1 FAILED -> CRASH_LOOP (circuit OPEN for 5s: trial run failed after 2.1s)
[event] api-1 UNHEALTHY -> FAILED (health check failed (tcp:8765), exit code 1 after 14922ms)
[event] api-1 FAILED -> BACKOFF (always restart (exit code 1))
[event] api-1 BACKOFF -> RESTARTING (restart by always)
[event] api-1 RESTARTING -> RUNNING (restarted pid=19404)
cc> status cb
  cb-1                   CRASH_LOOP 24740    4     3        -         code 3     OPEN, retry in 3s
cc> status api
api: 1/1 running, active, strategy=always:delay=1s, health=tcp:8765
  api-1                  RUNNING    19404    2     1        4s        code 1     -
cc> reconcile
reconcile: every workload matches its desired state
cc> exit
[containercraft] stopping all processes ...
[containercraft] bye
```

Exit code 1 for the killed server is what Windows reports for a forcibly terminated process.

Restarting the shell on the same data directory (real output):

```
[containercraft] restored workloads: api, cb, flaky; started api-2, cb-2
cc> list
NAME                 RUNNING   STATUS   COMMAND
api                  1/1       active   python samples/hang_server.py 8765 3
cb                   1/1       active   python samples/flaky.py
flaky                0/1       stopped  python samples/flaky.py
cc> status flaky
flaky: 0/1 running, stopped by user, strategy=always:delay=4s, health=alive
```

`flaky` stays stopped, and its changed strategy was saved. Afterwards, no `samples` Python processes
were left running (checked with `Get-CimInstance Win32_Process`).

### How it was verified

- `clean package` ran: 144/144 tests passed (results above).
- The demo script was run with the jar and the output was checked line by line against the
  lifecycle table and the strategy parameters.
- Restore was checked by starting the shell again on the same data directory.

## I. Common errors and debugging

| Symptom | Cause / fix |
|---|---|
| `error: invalid restart strategy: unknown parameter 'dealy'` | Typo in the spec; the message names the bad part. See the strategy reference in B. |
| Instance stays in `CRASH_LOOP` | The strategy gave up (backoff `attempts`, circuit `maxOpen`) or the circuit is OPEN (`retry in …` is shown). Fix the program, then `restart <name>`. |
| A clean exit is restarted again and again | That is `always`. Use `on-failure` for programs that are meant to finish. |
| `tcp:PORT` workload goes UNHEALTHY right after start | The program needs longer than the 3 s initial delay to open its port, or it listens on a different interface. The check connects to `127.0.0.1`. |
| Phase 2 demo output now shows `BACKOFF`/`RESTARTING` for `flaky` | Expected. The default strategy `always` now restarts crashed instances. |
| Two Phase 2 tests changed | `OrchestrationServiceTest` (renamed to `cleanExitUnderOnFailureStaysExited…`, now uses `on-failure`) and `CLIApplicationTest` (uses a one-attempt backoff and now also checks BACKOFF/RESTARTING/CRASH_LOOP). Both had asserted the Phase 2 rule "a crash stays FAILED", which Phase 3 replaces on purpose. |
| Strategy state resets after restarting ContainerCraft | By design (decision 6 in B); restart counts are kept. |

## J. Completion checklist

- [x] Four restart strategies behind one interface, created from spec strings by a factory
- [x] `RestartDecision` RESTART / WAIT / GIVE_UP (+ NO_RESTART); GIVE_UP → CRASH_LOOP (decision 5)
- [x] RecoveryManager: event-driven, on the control thread, generation-checked, honours manual stop
- [x] Manual stop during BACKOFF cancels the restart (unit test, integration test and demo)
- [x] Health checks `alive` / `tcp:PORT`; UNHEALTHY; kill and recover a hung process
- [x] Reconciliation: desired versus actual, no duplicate recovery, `tryLock` against user actions
- [x] `set-strategy` (saved), `reconcile`, `--health`, a richer `status`
- [x] Old Phase 2 data files still load
- [x] 144 tests pass on Windows; demo and restore run with the jar
- [x] CLAUDE.md and README.md status updated

### Known limitations (carried forward)

- No isolation and no CPU/memory enforcement on real processes.
- Health checks are only `alive` and a TCP connect, with no HTTP request.
- Strategy state lives in memory only.
- Supervision lasts as long as the shell is open.
- Not checked by hand yet: interactive keyboard use, and Ctrl+C in the shell on Windows.

### Thread-safety notes

- **Three kinds of threads:** the CLI thread, the process-exit threads, and one control thread.
  All changes to an instance happen inside `synchronized (instance)`. Listeners are notified after
  the lock is released.
- **Nothing slow runs under a lock:** blocking stops and health probes run outside the instance lock.
- **Stale work is ignored:** every scheduled or asynchronous action re-checks the generation and
  state before it acts.
- **Shutdown:** `close()` stops the control thread before it stops processes, so no automatic
  restart can race with shutdown.
