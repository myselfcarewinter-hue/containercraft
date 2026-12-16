# Phase 2 — Lifecycle State Machine, Process Registry, Persistence and Interactive CLI

## A. Objective
Turn the Phase 1 "run one process and wait" demo into a **supervisor that stays alive**:

- every instance has a lifecycle state, changed only through a validated transition table;
- deployed workloads and their instances are tracked in a registry;
- desired state and last known process records are saved to files and restored on startup;
- an interactive shell (`containercraft shell`) offers `deploy`, `list`, `status`, `stop`, `start`,
  `restart`, `scale`, `remove` and `logs`;
- a deliberate stop is never reported as a failure, and a stopped workload is never started
  automatically, not even after a restart of ContainerCraft.

Not in this phase: automatic restart after a crash (restart strategies, Phase 3), health checks
(Phase 3), the event log (Phase 6). A crashed instance stays `FAILED` until the user restarts it.

## B. Architecture

```
  ContainerCraft  ── "shell" ──►  CLIApplication ──parse──► CommandParser ──► «sealed» Command
                                        │ execute()                            (Deploy, Stop, ...)
                                        ▼
                               OrchestrationService            (application service; the CLI
                                 │        │        │            never touches the parts below)
                    ┌────────────┘        │        └──────────────┐
                    ▼                     ▼                       ▼
            ProcessRegistry        ProcessManager  ──uses──►  FileStateStore («interface» StateStore)
            name → Workload          │   │                      workloads.json
                                     │   │ uses                 process-records.json
            Workload                 │   ▼                      (JsonFiles: Jackson, atomic replace)
             └─ ProcessInstance ◄────┘  «interface» WorkloadRunner  (Phase 1, unchanged)
                  └─ StateMachine            └─ OsProcessRunner ─► RunHandle.onExit()
                     (EnumMap table)
                                     ProcessManager ──notifies──► «interface» InstanceListener
                                                                   ├─ OrchestrationService (save records)
                                                                   └─ CLIApplication ([event] lines)
```

**Dependencies on earlier modules:** `WorkloadRunner`/`RunHandle`/`ExitInfo` (lifecycle input),
`ProcessIdentity` (orphan detection), `WorkloadConfig` (desired state), `IdGenerator`, `LogTail`.
**Modules that will depend on this:** RecoveryManager and HealthChecker (Phase 3) will listen to
`InstanceListener` and use the BACKOFF/RESTARTING/CRASH_LOOP/UNHEALTHY states already in the table;
ReconciliationEngine (Phase 3) will use `ProcessRegistry` + `ProcessManager`; the event log
(Phase 6) will become another `InstanceListener`.

### Lifecycle table (`StateMachine`)

| From | Allowed next states |
|---|---|
| PENDING | STARTING, STOPPED |
| STARTING | RUNNING, FAILED, EXITED, STOPPING |
| RUNNING | UNHEALTHY, FAILED, EXITED, STOPPING |
| UNHEALTHY | RUNNING, FAILED, EXITED, STOPPING |
| FAILED | BACKOFF, CRASH_LOOP, STARTING, STOPPED |
| EXITED | BACKOFF, CRASH_LOOP, STARTING, STOPPED |
| BACKOFF | RESTARTING, STOPPED |
| RESTARTING | RUNNING, FAILED, EXITED, STOPPING |
| CRASH_LOOP | RESTARTING, STARTING, STOPPED |
| STOPPING | STOPPED |
| STOPPED | STARTING |

- `EXITED` is one state more than the spec lists: "ended by itself with exit code 0". Without it a
  finished batch job would have to be shown as FAILED.
- `STARTING` is the path for a start the **user** asked for; `BACKOFF → RESTARTING` is the
  **automatic** path (Phase 3). STOPPED has no edge into BACKOFF or RESTARTING, so the table itself
  enforces "a manually stopped instance is never restarted automatically".
- Phase 2 uses PENDING, STARTING, RUNNING, FAILED, EXITED, STOPPING, STOPPED. The other four are
  defined and tested now so Phase 3 does not have to change the table.

### Design decisions taken in this phase
1. **Decision A1 (CLI mode):** implemented as recommended in `docs/00-SPEC-REVIEW.md`: an
   interactive shell keeps one JVM alive. The student asked to go ahead with Phase 2 on this basis.
   Commands can also be piped in from a file (scripts, tests, demos).
2. **Enum + `EnumMap` table instead of one class per state** (decision 4). The states have no
   behaviour of their own, only allowed successors; the spec warns against classes that exist only
   to show a pattern.
3. **Jackson for JSON** (decision 9 allowed it in Phase 2). Records map to JSON without hand-written
   parsing; the same library will write the JSON Lines event log in Phase 6. Because Jackson is now
   a runtime dependency, `pom.xml` also gets the **maven-shade-plugin**, so the jar still runs with
   plain `java -jar`.
4. **Real process = RUNNING as soon as the OS created it.** There is no readiness check yet; that
   belongs to health checks in Phase 3.
5. **Orphans are stopped, not adopted.** If the JVM was killed (Task Manager, `Stop-Process -Force`,
   power loss), its children keep running on Windows. On the next start, a saved record whose PID
   **and** OS start time match a live process proves the process is ours; it is stopped because its
   logs and exit can no longer be supervised properly, then the workload is started fresh. A record
   without a start time is never acted on (cannot prove ownership).
6. **`process-records.json` is a projection** (decision 2). From Phase 6 the event log is the source
   of truth; this file can then be rebuilt from it.

## C. Class responsibilities

| Class | Package | Responsibility | OOP / pattern |
|---|---|---|---|
| `LifecycleState` | lifecycle | The 11 states; `hasProcess()`, `isDown()` | enum |
| `StateMachine` | lifecycle | Transition table, validation, bounded history | **State** (table form), encapsulation |
| `StateChange` | lifecycle | One recorded transition (from, to, time, reason) | immutable record |
| `IllegalTransitionException` | lifecycle | Thrown for a transition the table forbids | |
| `ProcessInstance` | model | One replica slot (`web-2`): state, handle, identity, generation, run count, last exit | encapsulation; per-instance lock |
| `Workload` | model | Desired config + manual-stop flag + instance slots | composition |
| `InstanceView` | model | Read-only snapshot for CLI and files | immutable record |
| `ProcessRegistry` | process | Deployed workloads by name; atomic register | Repository (in memory) |
| `ProcessManager` | process | launch / stop / restart / remove; turns runner exits into transitions; notifies listeners | composition (uses `WorkloadRunner`), **Observer** subject |
| `InstanceListener` | process | Callback for every lifecycle change | **Observer** |
| `OrchestrationService` | control | One method per user action; saving; restore + orphan cleanup; shutdown | application service, composition |
| `WorkloadView`, `RestoreReport` | control | Results returned to the CLI | records |
| `StateStore` | persistence | Where state is kept (interface) | **abstraction**, Repository |
| `FileStateStore` | persistence | JSON files under the data dir; version check | polymorphism (implements `StateStore`) |
| `JsonFiles` | persistence | Shared Jackson mapper; atomic write with Windows retry | |
| `WorkloadSpec`, `WorkloadsFile` | persistence | JSON form of desired state + id counters | records (keeps `WorkloadConfig` format-free) |
| `ProcessRecord`, `ProcessRecordsFile` | persistence | JSON form of last known instance state + identity | records |
| `CommandParser` | cli | Line → words (quotes, Windows backslashes) → `Command` | pure functions |
| `Command` | cli | Sealed interface; one record per command | **Command** pattern (sealed records) |
| `CLIApplication` | cli | Read–parse–execute loop; prints tables and `[event]` lines | |
| `ContainerCraft` | root | Adds `shell` (keeps Phase 1 `run`) | |

### Important methods explained
- **`StateMachine.transitionTo(to, at, reason)`** — checks the table; if the move is not allowed it
  throws `IllegalTransitionException` and the state stays unchanged; otherwise records a
  `StateChange` (the last 50 are kept).
- **`ProcessManager.launch(w, inst, reason)`** — under the instance lock: refuses if the slot cannot
  go to STARTING (already running or stopping), moves to STARTING, increments the **generation**,
  calls `runner.start`, saves PID + OS start time, moves to RUNNING. A `LaunchException` moves the
  slot to FAILED with the error text. After releasing the lock it registers the exit callback and
  notifies listeners.
- **`ProcessManager.onExit(inst, gen, exit)`** — runs on the runner's exit thread. Ignores the
  callback if the generation changed (late exit of an older run) or if the exit was requested
  (`stopRequested`, STOPPING). Otherwise exit code 0 → EXITED, anything else → FAILED.
- **`ProcessManager.stop(w, inst, reason)`** — sets STOPPING under the lock, calls the blocking
  `RunHandle.stop(grace)` **outside** the lock, then sets STOPPED. A slot with no process goes
  straight to STOPPED.
- **`OrchestrationService.stop(name)`** — saves `stopped=true` **before** stopping anything, so even
  a crash half-way leaves the user's intent on disk.
- **`OrchestrationService.restore(autostart)`** — loads `workloads.json` (refuses to continue if it is
  unreadable, so it can never be overwritten with an empty list), stops verified orphans from
  `process-records.json`, restores id counters, registers workloads, and starts those that were not
  stopped.
- **`OrchestrationService.close()`** — stops all instances in parallel (virtual threads), saves the
  records, closes the runner. Idempotent: called by `exit` and by the Ctrl+C shutdown hook.
- **`JsonFiles.write(file, value)`** — writes a temp file in the same folder and renames it over the
  target (`ATOMIC_MOVE`), retrying briefly if Windows reports "access denied" because a scanner has
  the old file open.

## D/E. Code and file locations
```
pom.xml                                   (+ Jackson 2.17.2, + maven-shade-plugin 3.6.0)
src/main/java/com/containercraft/
  ContainerCraft.java                     (changed: new "shell" command)
  lifecycle/ LifecycleState.java, StateMachine.java, StateChange.java, IllegalTransitionException.java
  model/     ProcessInstance.java, Workload.java, InstanceView.java   (+ ProcessIdentity from Phase 1)
  process/   ProcessManager.java, ProcessRegistry.java, InstanceListener.java
  control/   OrchestrationService.java, WorkloadView.java, RestoreReport.java
  persistence/ StateStore.java, FileStateStore.java, JsonFiles.java,
               WorkloadSpec.java, WorkloadsFile.java, ProcessRecord.java, ProcessRecordsFile.java
  cli/       CLIApplication.java, CommandParser.java, Command.java, CommandParseException.java
  util/      IdGenerator.java             (changed: ensureAbove + snapshot)
src/test/java/com/containercraft/
  lifecycle/StateMachineTest.java         process/ProcessManagerTest.java
  persistence/FileStateStoreTest.java     control/OrchestrationServiceTest.java
  cli/CommandParserTest.java, CLIApplicationTest.java
  util/IdGeneratorTest.java               (changed: + ensureAbove test)
samples/ ticker.py (new long-running sample), phase2-demo.txt (demo script)
```

**Changes to existing files, and why:**
- `IdGenerator` — added `ensureAbove()` and `snapshot()`, so the counters can be saved and restored.
  Without this, a restarted ContainerCraft would hand out `web-1` again and append to the log file
  of an older run (the Phase 1 doc listed this as a known limitation).
- `ContainerCraft` — added the `shell` command; `run` is unchanged.
- `pom.xml` — Jackson dependencies and the shade plugin (see decision 3).
- `.gitignore` — added `cc-demo/` (demo data folder).
- No Phase 1 runner class was changed.

**Data directory** (default `cc-data/`, change with `--data`):
```
cc-data/workloads.json          desired state + instance-id counters
cc-data/process-records.json    last known state, PID, OS start time of every instance
cc-data/logs/<workload>/<instance>.out.log / .err.log
```
Example `workloads.json` (real file from the demo below, shortened):
```json
{
  "version" : 1,
  "workloads" : [ {
    "name" : "flaky",
    "command" : [ "python", "samples/flaky.py" ],
    "desiredInstances" : 1,
    "restartStrategy" : "always",
    "stopGraceMs" : 5000,
    "stopped" : true
  }, ... ],
  "instanceCounters" : { "flaky" : 1, "ticker" : 3 }
}
```

**Deviation from the suggested package structure:** `OrchestrationService` lives in `control/`
(the spec names the class but gives it no package); `InstanceListener` is in `process/`; the JSON
record types are in `persistence/`.

## F. Build commands
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
```
```bash
mvn clean package      # Linux/macOS with Maven installed
```
The first build downloads `maven-shade-plugin` from Maven Central (internet needed once).

## G. Test commands
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=StateMachineTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=OrchestrationServiceTest"
```
Run the shell:
```powershell
java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell                      # interactive
Get-Content samples\phase2-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo
```
Options: `--data DIR` (default `cc-data`), `--no-autostart` (restore workloads but start nothing),
`--no-prompt`.

## H. Expected output
`mvn-local.ps1 clean package` on Windows (real run, 2026-12-09, JDK 25 with `--release 21`):
```
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.cli.CLIApplicationTest
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.cli.CommandParserTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.config.WorkloadConfigTest
[INFO] Tests run: 14, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.control.OrchestrationServiceTest
[INFO] Tests run: 29, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.lifecycle.StateMachineTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.model.ProcessIdentityTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.persistence.FileStateStoreTest
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.process.ProcessManagerTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.runner.OsProcessRunnerTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.util.IdGeneratorTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.util.LogTailTest
[INFO] Tests run: 105, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
(`StateMachineTest` shows 29 because two parameterized tests run once per state: 7 + 2 × 11.)

**Demo 1, the demo script** (real output, Windows, PIDs will differ):
```
> Get-Content samples\phase2-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo
[containercraft] data directory: C:\Users\mysel\Projects\containercraft\cc-demo
ContainerCraft shell. Type 'help' for commands, 'exit' to quit.
cc> deploy ticker --instances 2 --env TICKER_NAME=demo -- python samples/ticker.py
[event] ticker-1 PENDING -> STARTING (deploy)
[event] ticker-1 STARTING -> RUNNING (started pid=3104)
[event] ticker-2 PENDING -> STARTING (deploy)
[event] ticker-2 STARTING -> RUNNING (started pid=21164)
deployed ticker (2 instances)
  INSTANCE               STATE      PID      RUNS  UPTIME    LAST EXIT
  ticker-1               RUNNING    3104     1     0s        -
  ticker-2               RUNNING    21164    1     0s        -
cc> deploy flaky -- python samples/flaky.py
[event] flaky-1 PENDING -> STARTING (deploy)
[event] flaky-1 STARTING -> RUNNING (started pid=14920)
deployed flaky (1 instance)
  ...
cc> list
NAME                 RUNNING   STATUS   COMMAND
flaky                1/1       active   python samples/flaky.py
ticker               2/2       active   python samples/ticker.py
cc> sleep 3500
[event] flaky-1 RUNNING -> FAILED (exit code 3 after 2096ms)
cc> status flaky
flaky: 0/1 running, active, strategy=always
  command: python samples/flaky.py
  INSTANCE               STATE      PID      RUNS  UPTIME    LAST EXIT
  flaky-1                FAILED     14920    1     -         code 3
cc> logs flaky --stderr
  flaky.py: simulated fatal error!
cc> logs ticker --instance ticker-2 --lines 3
  demo: tick 2
  demo: tick 3
  demo: tick 4
cc> stop flaky
[event] flaky-1 FAILED -> STOPPED (manual stop)
stopped flaky (it will not be restarted automatically; use 'start')
cc> scale ticker 3
[event] ticker-3 PENDING -> STARTING (scale up)
[event] ticker-3 STARTING -> RUNNING (started pid=1688)
ticker: 3/3 running, active, strategy=always
  ...
cc> deploy ticker -- python samples/ticker.py
error: workload 'ticker' is already deployed
cc> status nope
error: no workload named 'nope'
cc> exit
[containercraft] stopping all processes ...
[event] ticker-1 RUNNING -> STOPPING (shutdown)
  ...
[event] ticker-3 STOPPING -> STOPPED (shutdown)
[containercraft] bye
```
(`strategy=always` is the saved setting; it has no effect until Phase 3, which is why flaky stays FAILED.)

**Demo 2, restore after restart** (real output): `ticker` comes back with new ids (no reuse),
`flaky` stays down because the user stopped it.
```
> Get-Content p4.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo    # p4.txt: list, exit
[containercraft] restored workloads: flaky, ticker; started ticker-4, ticker-5, ticker-6
cc> list
NAME                 RUNNING   STATUS   COMMAND
flaky                0/1       stopped  python samples/flaky.py
ticker               3/3       active   python samples/ticker.py
```

**Demo 3, orphan cleanup after the JVM was killed** (real output). The shell was started, then its
JVM was killed with `Stop-Process -Force` (no shutdown hook runs). Its three Python children kept
running. On the next start:
```
orphan check: ticker-7 pid=4388 alive=True        (after the kill, before restarting)
orphan check: ticker-8 pid=8592 alive=True
orphan check: ticker-9 pid=16084 alive=True
> ... shell --data cc-demo
[containercraft] stopped leftover process from an earlier run: ticker-7 (pid 4388)
[containercraft] stopped leftover process from an earlier run: ticker-8 (pid 8592)
[containercraft] stopped leftover process from an earlier run: ticker-9 (pid 16084)
[containercraft] restored workloads: flaky, ticker; started ticker-10, ticker-11, ticker-12
after restart: pid 4388 alive=False
after restart: pid 8592 alive=False
after restart: pid 16084 alive=False
```

**Demo 4, corrupt saved state** (real output): ContainerCraft refuses to start (exit code 1)
and leaves the file untouched.
```
[containercraft] cannot load saved state: cannot parse cc-demo\workloads.json: Unexpected character ('b' (code 98)): was expecting double-quote to start field name
[containercraft] fix or move the file, then start again.
```
Phase 1's `run` command still works with the new jar (`Hello.java` → `EXITED normally exitCode=0`).

### How it was verified
On Windows, 2026-12-09: `mvn-local.ps1 clean package` → **105 tests, 0 failures, BUILD SUCCESS**;
then demos 1–4 above, all run with the built jar.

Two bugs were found while verifying, and fixed before the final run:
1. **Instance-id counter saved too early.** The first test run had 1 failure
   (`deployStartsDesiredInstancesAndSavesIt`: expected counter 2, was null). Root cause: `deploy`
   saved `workloads.json` *before* creating the instance slots, so the counter on disk was behind
   the ids in use. After a crash, ids (and log files) could have been reused. Fix: save again after
   new slots are created (`deploy` and `bringUp`).
2. **Byte-order mark from Windows PowerShell.** Piping a script into the shell turned the first
   line into an unknown command (`?status`). Root cause, checked by dumping the bytes: Windows
   PowerShell sends `EF BB BF` (a UTF-8 BOM) before piped text, and Java reads it as an invisible
   `\uFEFF` glued to the first word. Fix: `CLIApplication` drops a leading `\uFEFF` from each line.
   Regression test: `CLIApplicationTest.byteOrderMarkFromWindowsPipeIsIgnored`.

## I. Common errors and debugging

| Symptom | Cause | Fix |
|---|---|---|
| `cannot load saved state: cannot parse ...workloads.json` | File edited by hand and broken, or truncated | Fix the JSON or move the file away; ContainerCraft never overwrites it in this case |
| `has format version N; this program understands version 1 to 1` | File written by a newer ContainerCraft | Use the newer version, or move the file |
| `error: workload 'x' is already deployed` | `deploy` used twice | `scale`, `restart`, or `remove` then `deploy` |
| Instance stays `FAILED` | No automatic restart in Phase 2 | `restart <name>` or `start <name>`; Phase 3 adds strategies |
| `launch error: failed to launch [python3] ...` in `status` | Program not on PATH (Windows uses `python`) | Use the right name; `remove` and `deploy` again |
| First piped command is "unknown" (older build) | PowerShell BOM, fixed in this phase | Rebuild; or pipe from `cmd /c type file` |
| Workload starts again after reopening the shell | It was not stopped; `exit` stops processes but keeps workloads deployed | `stop <name>` before `exit`, or use `--no-autostart` |
| `[WARNING] ... define 2 overlapping resources: META-INF/LICENSE` during package | Jackson jars all contain a LICENSE file; shade keeps one | Harmless |
| `Failed to delete ...containercraft-0.1.0-SNAPSHOT.jar` on `clean` | The jar is in use (a running shell, or a virus scanner briefly) | Close the shell; run the build again |
| `[containercraft] could not save process records` | Disk full or folder not writable | Supervision continues; fix the folder |

## J. Completion checklist
- [x] `LifecycleState` + `StateMachine` with validated transitions; illegal ones rejected, state unchanged
- [x] Manual stop: STOPPED cannot reach the automatic path (BACKOFF/RESTARTING) — tested
- [x] `ProcessInstance`, `Workload`, `ProcessRegistry`, `ProcessManager`
- [x] Exit callbacks never overwrite a deliberate STOPPED (stopRequested + STOPPING check + generation)
- [x] Late exit of an old run cannot change a new run (generation counter) — tested
- [x] Launch failure → FAILED with the error shown in `status`
- [x] File persistence: `workloads.json`, `process-records.json`, atomic replace, version check
- [x] Corrupt `workloads.json` stops startup instead of being overwritten — tested and demonstrated
- [x] Instance ids never reused across restarts — tested and demonstrated
- [x] Manual stop survives a restart of ContainerCraft — tested and demonstrated
- [x] Orphan cleanup with PID + start-time verification; unverifiable and PID-reused processes left alone — tested; demonstrated on Windows
- [x] Interactive shell: deploy, list, status, stop, start, restart, scale, remove, logs, sleep, help, exit
- [x] CLI calls only `OrchestrationService` (no direct access to registry or processes)
- [x] `mvn-local.ps1 clean package` on Windows: 105/105 passed
- [ ] Interactive use with a real keyboard (prompt `cc>`) — only piped input was run here; please try
      `java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell` yourself
- [ ] Ctrl+C in the shell on Windows (the same `close()` path is covered by tests and by `exit`)
- [ ] Linux/macOS run of this phase (not available here)

### Known limitations (carried forward)
- No automatic restart, no health checks, no reconciliation loop (Phase 3).
- The shell is the only way to supervise; closing it stops the processes (decision A1). A daemon is optional later.
- No event log yet; `process-records.json` is a snapshot, not a history (Phase 6).
- Real processes count as RUNNING as soon as they start (no readiness check).
- Logs are appended forever; no rotation.
- Windows `destroy()` is forceful, so "graceful" stop is not graceful on Windows.

### Thread-safety notes
- One lock per `ProcessInstance`; all state changes of an instance happen inside it.
- `RunHandle.stop()` (can take seconds) is called **outside** the lock; STOPPING blocks a parallel launch.
- Listeners run after the lock is released, so saving records (which reads every instance) cannot deadlock.
- `ProcessRegistry`: `ConcurrentHashMap.putIfAbsent` makes duplicate deploys impossible even from two threads.
- `Workload`: volatile config/flag, `ConcurrentSkipListMap` of instances.
- `OrchestrationService` save methods are synchronized; `FileStateStore` methods too.
- Stopping many instances uses virtual threads (Java 21), so N instances take about one grace period.
