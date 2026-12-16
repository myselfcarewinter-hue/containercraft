# Phase 1 — Project Setup, Runner Abstraction and Real Process Execution

## A. Objective
Launch **real operating-system processes** from Java behind a common `WorkloadRunner` interface:
get the PID, capture stdout/stderr into files, detect termination without polling, stop processes
safely (including their children), and never confuse "we stopped it" with "it crashed".

## B. Architecture

```
            ContainerCraft (Phase 1 "run" command)
                         │ uses
                         ▼
   WorkloadConfig ──► «interface» WorkloadRunner ──start()──► «interface» RunHandle
   (Builder,           ▲                                        ▲
    immutable)         │ implements                             │ implements
                 OsProcessRunner ───────creates────────► OsRunHandle
                       │                                        │
                 ProcessBuilder                         Process / ProcessHandle
                 Redirect.appendTo(file)                onExit() → ExitInfo
                                                        ProcessIdentity (PID + start time)
   (Phase 4) SimulatedRunner ──implements──► WorkloadRunner
```

Key idea: everything above the runner (recovery, reconciliation, chaos, CLI) will depend only on
`WorkloadRunner`/`RunHandle`. Swapping real ↔ simulated is then just passing a different object —
**polymorphism** doing real work, not a demo.

**Dependencies on earlier modules:** none (first phase).
**Modules that will depend on this:** ProcessManager & registry (Phase 2), RecoveryManager (Phase 3),
SimulatedRunner (Phase 4), ChaosInjector `ProcessCrash` (Phase 5).

## C. Class responsibilities

| Class | Package | Responsibility | OOP / pattern |
|---|---|---|---|
| `WorkloadConfig` | config | Immutable "what to run"; validates all fields, reports all errors | **Builder**, encapsulation, immutability |
| `ResourceConfig` | config | CPU/memory request (record). Hint for the simulator only — not enforced | value object |
| `ConfigValidationException` | config | Carries the full list of validation errors | |
| `WorkloadRunner` | runner | Abstraction over the execution mechanism | **abstraction**, Strategy-like |
| `RunHandle` | runner | Control one running instance (pid, alive, onExit, stop, logs) | abstraction; `Optional` for "not applicable" |
| `OsProcessRunner` | runner | Starts real processes with `ProcessBuilder`; tracks them; stops all on `close()` | polymorphism, composition |
| `OsRunHandle` | runner | Wraps `Process`; turns `onExit()` into `ExitInfo`; two-phase stop | encapsulation (package-private) |
| `ExitInfo` | runner | How a run ended, incl. `stopRequested` | immutable record |
| `ProcessSnapshot` | runner | OS-reported info from `ProcessHandle.Info` | |
| `RunnerKind` | runner | Labels data as real vs. simulated | |
| `LaunchException` | runner | Checked: launch failure is expected and recoverable | |
| `ProcessIdentity` | model | PID + start time, guards against PID reuse | |
| `TimeProvider` | util | Injectable clock (virtual clock in Phase 4) | dependency injection |
| `IdGenerator` | util | `payment-service-1`, `-2`…; thread-safe | |
| `LogTail` | util | Last N lines via NIO, reading backwards | |
| `ContainerCraft` | root | Phase 1 demo command `run` | |

### Important methods explained
- **`OsProcessRunner.start()`** — validates the working dir, creates `logs/<workload>/`, builds a
  `ProcessBuilder` with `Redirect.appendTo` for both streams, starts the process, closes its stdin,
  wraps it in an `OsRunHandle`, and tracks it in a concurrent set.
- **`OsRunHandle` constructor** — registers `process.onExit().whenCompleteAsync(...)`. When the OS
  reports the exit, it builds `ExitInfo` (exit code, `stopRequested`, times) and completes the
  handle's future. No polling thread, no thread per process.
- **`OsRunHandle.stop(grace)`** — (1) set `stopRequested=true`, (2) snapshot descendants, (3)
  `destroy()` parent and children, (4) wait `grace`, (5) `destroyForcibly()` survivors, (6) return
  the `ExitInfo`. Step 1 before step 3 is what makes the verdict reliable.
- **`OsProcessRunner.close()`** — signals *all* processes first, then waits, so 10 processes take
  ~one grace period, not ten. Used by the JVM shutdown hook.
- **`ProcessIdentity.findLive()`** — returns the process only if PID *and* start time match.

## D/E. Code and file locations
```
pom.xml
src/main/java/com/containercraft/
  ContainerCraft.java
  config/  WorkloadConfig.java, ResourceConfig.java, ConfigValidationException.java
  model/   ProcessIdentity.java
  runner/  WorkloadRunner.java, RunHandle.java, OsProcessRunner.java, OsRunHandle.java,
           ExitInfo.java, ProcessSnapshot.java, RunnerKind.java, LaunchException.java
  util/    TimeProvider.java, IdGenerator.java, LogTail.java
src/test/java/com/containercraft/
  config/WorkloadConfigTest.java      model/ProcessIdentityTest.java
  runner/OsProcessRunnerTest.java     util/LogTailTest.java, IdGeneratorTest.java, TestFiles.java
  testapps/TestApp.java, JavaCommand.java   (a tiny Java program the tests launch as a child)
samples/ flaky.py, Hello.java, hello.c
```

**Deviation from the suggested package structure:** `ProcessIdentity` was added to `model/`, and
`ExitInfo`/`RunHandle`/`ProcessSnapshot` to `runner/`. `ProcessInstance`, `ProcessManager` and
`ProcessRegistry` are deliberately left for Phase 2, where they are needed.

## F. Build commands
Windows without Maven on PATH (downloads Maven 3.9.11 on first use):
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
```
With Maven installed:
```bash
mvn -v                 # must show Java 21
mvn clean compile
mvn package            # builds target/containercraft-0.1.0-SNAPSHOT.jar (also runs tests)
```

## G. Test commands
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=OsProcessRunnerTest"
```
```bash
mvn test
mvn test -Dtest=OsProcessRunnerTest              # one class
mvn test -Dtest=OsProcessRunnerTest#deliberateStopIsNotReportedAsCrash   # one method
```

## H. Expected output
`mvn test` should end like this (the counts are real; timings will differ):
```
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.config.WorkloadConfigTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.model.ProcessIdentityTest
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.runner.OsProcessRunnerTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.util.IdGeneratorTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.util.LogTailTest
[INFO] Tests run: 32, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

Demo on Windows (real output, 2026-12-08, `mvn-local.ps1 clean package` then the jar):
```
> java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name flaky-py -- python samples\flaky.py
[containercraft] started flaky-py-1 pid=17928
[containercraft] stdout -> cc-data\logs\flaky-py\flaky-py-1.out.log
[containercraft] stderr -> cc-data\logs\flaky-py\flaky-py-1.err.log
[containercraft] flaky-py-1 CRASHED exitCode=3 uptime=2439ms
[containercraft] last stdout lines:
    flaky.py: starting up
    flaky.py: working... tick 0
    ...
[containercraft] last stderr lines:
    flaky.py: simulated fatal error!

> java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name hello-java -- java samples\Hello.java
[containercraft] hello-java-1 EXITED normally exitCode=0 uptime=4421ms

> java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name ghost -- nope-binary
launch failed: failed to launch [nope-binary]: Cannot run program "nope-binary": CreateProcess error=2, ...

> java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name BAD_NAME --
config error: name must match ^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$ (got 'BAD_NAME')
config error: command must not be empty
```
Exit codes: 1 (crash), 0 (normal), 1 (launch failed), 2 (invalid config).

Earlier demo (output captured on Linux during development; the log paths are shown as they appear with the
default `--logs` location, and your PIDs will differ):
```
$ java -jar target/containercraft-0.1.0-SNAPSHOT.jar run --name flaky-py -- python3 samples/flaky.py
[containercraft] started flaky-py-1 pid=1918
[containercraft] stdout -> cc-data/logs/flaky-py/flaky-py-1.out.log
[containercraft] stderr -> cc-data/logs/flaky-py/flaky-py-1.err.log
[containercraft] flaky-py-1 CRASHED exitCode=3 uptime=2054ms
[containercraft] last stdout lines:
    flaky.py: starting up
    flaky.py: working... tick 0
    ...
[containercraft] last stderr lines:
    flaky.py: simulated fatal error!
```
Other demos: `-- java samples/Hello.java` → `EXITED normally exitCode=0`; compile `hello.c` with
gcc then `-- ./samples/hello`. Press Ctrl+C during a long-running workload: the child is stopped,
not orphaned.

### How it was verified
**On Windows (2026-12-08):** `mvn-local.ps1 clean package` with JDK 25 (`--release 21`):
**32 tests run, 0 failures, BUILD SUCCESS**, jar built; the four demos above were run.

The first `mvn test` run on Windows had **2 failures** (`capturesStdoutAndStderrIntoSeparateFiles`,
`passesEnvironmentVariables`): the last log line came back as `"hello-stdout\r"`.
Root cause: Windows programs end lines with `\r\n`; `LogTail` dropped the trailing `\n` but kept
the `\r` of the last line (lines before it were fine because the split regex is `\r?\n`). Fix in
`LogTail.lastLines`: also drop a `\r` right before the final `\n`. Regression test added:
`LogTailTest.handlesWindowsLineEndings` (hence 32 tests instead of 31). The process runner itself
was not at fault.

Before that, on Linux, Maven could not download JUnit in the development sandbox (no network), so verification used
`javac -Xlint:all` (zero warnings) plus a minimal stand-in for JUnit's `@Test`/`@BeforeEach`/
`@AfterEach`/`Assertions` to execute all 31 tests: **31 passed, three consecutive runs**, no leftover
child processes. The demo, bad-config, missing-binary and Ctrl+C scenarios were run manually.
(That was before the Windows run above.)

## I. Common errors and debugging

| Symptom | Cause | Fix |
|---|---|---|
| `release version 21 not supported` | Maven uses an older JDK | Set `JAVA_HOME` to JDK 21; check `mvn -v` |
| `LaunchException: Cannot run program "python3"` | Not on PATH (Windows often uses `python` or `py`) | Use the right name for your OS |
| Stderr test sees `Picked up JAVA_TOOL_OPTIONS` | That env var is set on the machine; the JVM prints a notice | Harmless; tests already tolerate it |
| Windows: stop is instant, never graceful | `destroy()` is forceful on Windows | Expected; documented OS difference |
| Python output appears only at exit | Python buffers stdout when not a terminal | `print(..., flush=True)` or run `python3 -u` |
| `Exec format error` for a `.sh` | Script lacks shebang or execute bit | `chmod +x`, add `#!/bin/bash`, or run `bash script.sh` |

## J. Completion checklist
- [x] Maven project, Java 21, JUnit 5
- [x] `WorkloadRunner` / `RunHandle` abstraction ready for a simulated implementation
- [x] Real processes via `ProcessBuilder`; PID via `Process.pid()`; info via `ProcessHandle.Info`
- [x] stdout/stderr captured to per-instance files (no pipe deadlock)
- [x] Termination detected via `onExit()` (no polling)
- [x] Graceful → forced stop, including child processes
- [x] `stopRequested` distinguishes deliberate stops from crashes
- [x] PID-reuse protection (`ProcessIdentity`)
- [x] Shutdown hook stops children on Ctrl+C
- [x] Runs Java, Python and C programs (verified on Linux)
- [x] `mvn test` / `mvn package` on Windows: 32/32 passed (after the CRLF fix in `LogTail`)
- [x] Demos verified on Windows: Python crash, Java normal exit, missing binary, invalid config
- [ ] Ctrl+C during a long run re-checked on Windows (verified on Linux only; the stop/close paths
      are covered by `OsProcessRunnerTest` on Windows)
- [ ] macOS (not available)

### Known limitations (carried forward)
- Instance counters reset per JVM run (Phase 2 persists them).
- No lifecycle states yet — `ExitInfo` is the raw signal the Phase 2 state machine will consume.
- Logs are appended forever; rotation is out of scope unless time allows.
- Real CPU %/memory are **not** measured (portable Java API does not offer them).
- Windows `destroy()` is forceful, so there is no graceful stop on Windows.

### Thread-safety notes
- `WorkloadConfig`, `ExitInfo`, `ProcessIdentity`: immutable.
- `OsProcessRunner.live`: `ConcurrentHashMap.newKeySet()`.
- `OsRunHandle.stopRequested`: `AtomicBoolean`, written before `destroy()`.
- Exit callbacks run on one dedicated daemon thread (ordered); if that pool is shut down they run
  inline so an exit is never lost.
