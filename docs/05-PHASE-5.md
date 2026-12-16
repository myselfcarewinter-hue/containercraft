# Phase 5 — Chaos Injection and Metrics Collection

## A. Objective

1. **MetricsCollector**: measure how well workloads are kept running: downtime, availability,
   failures, restarts, wasted restarts, crash-loop entries, MTTR, median recovery time and recovery
   success rate, plus time-averaged node load in the simulation. The definitions from
   `docs/00-SPEC-REVIEW.md` section C are finalized here (section B below).
2. **ChaosInjector** with the six spec scenarios: ProcessCrash, RandomCrash, StartupDelay,
   ResourceSpike, NodeOverload, RepeatedFailure. Configurable experiments: failure type, target,
   probability, duration, seed and failure time.
3. **Safety**: chaos on many workloads runs only in the simulation. Real-process chaos is a single
   shell command that ends one instance ContainerCraft launched itself, and only with `--confirm`.

Not in Phase 5: the event log and incidents (Phase 6), the PolicyEvaluator, reports and
recommendation (Phase 7). The `chaos --compare` table is a first look at strategy comparison, not
the Phase 7 evaluator.

## B. Architecture

```
                 lifecycle changes (InstanceListener, real AND simulated)
ProcessManager ───────────────────────────────────────────────► MetricsCollector ──► WorkloadMetrics
     ▲                                                                ▲                 NodeMetrics
     │ kill(inst, "chaos: ...")                                        │ sampleNodes() every 1 s (sim)
     │                                                                │
ChaosInjector ──schedules events──► SimulationEngine           Simulation (facade)
  (6 scenarios)                         │                            │
     │ setExtraStartup ───────────► SimulatedRunner                  │
     │ setExtraUsage / setBackgroundLoad ─► WorkerNode ◄── Cluster.memoryVictims (simulated OOM)
     │
real mode: shell "chaos-crash <id> --confirm" ─► OrchestrationService.chaosCrash ─► ProcessManager.kill
```

The MetricsCollector only **watches** lifecycle changes. Because the ProcessManager publishes the
same changes in real mode and in the simulation, one collector serves both (Observer pattern).
The ChaosInjector **acts** only through existing paths. A crash is `ProcessManager.kill`, so the
instance becomes FAILED and the **restart strategy decides what happens next**, exactly as after a
real crash.

### Metric definitions (final)

| Metric | Definition |
|---|---|
| Up instance | in state RUNNING **and** ready (its startup time is over). A real process is ready when started. UNHEALTHY, BACKOFF, RESTARTING, CRASH_LOOP, FAILED, STOPPED are not up. |
| Observation window | per workload: from its first lifecycle change (normally its deploy) until the report. |
| Downtime | time in the window with **fewer up instances than desired** (desired count at report time). Running degraded (e.g. 1 of 2) counts as downtime; so does startup time. **Time stopped by hand does not count** (changed 2026-12-15, student's decision): while every instance is stopped, observation is paused. |
| Availability | 1 − downtime / observed time (window minus time stopped by hand). |
| Failure | a change into FAILED (crash, kill, failed launch, simulated OOM). |
| Restart | a change into RESTARTING (automatic restart). |
| Wasted restart | a restart whose run fails again before staying up for the **stability window** (30 s), or fails to launch. A restarted run still up but younger than 30 s is not judged yet. |
| Crash-loop entries | changes into CRASH_LOOP (strategy gave up, or circuit breaker waiting). |
| Failure episode | per instance: starts at the first failure (or UNHEALTHY) while none is open; later failures join it. Ends with **recovery** when the instance is up and stays up for the stability window. A manual stop **abandons** it (not counted). |
| MTTR / median | mean / median of (start of the stable up period − episode start) over recovered episodes. |
| Recovery success rate | episodes recovered within the **recovery window** (5 min) ÷ decided episodes (recovered + still open after 5 min). Open episodes younger than 5 min are **OPEN** (pending) and left out. |
| Node figures (sim) | each node sampled every 1 s (virtual): mean load, mean CPU, mean memory, peak load, share of samples over capacity; and mean load imbalance (std dev of node loads). Estimates only. |

"Not applicable" is shown as `-` (for example no MTTR when nothing has recovered); it is never 0.

### How the collector stays correct (two real-mode problems found and fixed)
1. **Notifications can arrive out of order.** In real mode a process that dies at once can report
   FAILED before its RUNNING notification. So the collector does not trust the arrival order. On
   every notification it reads the instance's own history, which is in true order, and applies every
   change after the last one it applied. Duplicates are therefore harmless too.
2. **A change is visible a moment before its notification arrives.** The first real-process test run
   failed for this reason: the instance already showed 1 restart, but the collector still counted 0.
   Every report now catches up from each instance's history first, then reads the clock. So a report
   matches the instance states at the moment it is made.

### Chaos scenarios

All times are measured from the simulation start. A target is a workload name (all its instances)
or one instance id. Text form, as used by the `chaos` command:

| Scenario | Text form | What it does |
|---|---|---|
| ProcessCrash | `crash:target=svc-1-1,at=30s` | kills one running instance of the target (lowest id) |
| RandomCrash | `random-crash:p=0.1,every=10s[,target=svc-1][,from=0s][,until=5m]` | each tick, each running instance fails with probability p |
| StartupDelay | `startup-delay:target=svc-1,extra=20s,from=1m,until=3m` | runs started in the window need `extra` more to become ready |
| ResourceSpike | `resource-spike:target=svc-1,cpu=2,mem=3,at=1m,for=2m` | multiplies the estimated usage of running instances for a while |
| NodeOverload | `node-overload:node=node-1,cpu=2000,mem=6000,at=1m,for=2m` | adds background load to a node for a while |
| RepeatedFailure | `repeated-failure:target=svc-1-1,times=5,every=10s,at=30s` | kills the same instance each time it is running, `times` times |

**Simulated out-of-memory rule.** If a node's estimated memory goes over capacity (after a spike
or an overload), instances on it are ended, newest placement first, until it fits again. The
reason shown is `oom-killed (simulated): ...`. CPU overload does not kill; it only blocks new
placements and shows up as "overloaded" time.

**Fair comparison.** RandomCrash draws are seeded from (chaos seed, tick number, instance id). So
an instance that is running at the same tick under two strategies gets the same draw. The injector
can only hit instances that are running, so the number of injected crashes can still differ
between strategies; the compare table shows it (INJECTED column).

### Design decisions taken in this phase
1. **One collector for real and simulated runs**, fed by lifecycle changes. In Phase 6 it can
   subscribe to events instead; the definitions stay the same.
2. **Degraded counts as downtime** (fewer up than desired), as in the spec review's definition.
   This is strict: one crash-looping instance out of two gives low availability.
3. **Real-process chaos is deliberately small**: only `chaos-crash` of one instance, by instance id,
   through the handle ContainerCraft got at launch, never by PID lookup. It needs `--confirm`;
   without it the shell only says what would happen. The spec says "prefer simulation", so the
   other five scenarios are simulation-only.
4. **`RunHandle.readyAt()`** (a default method returning `startedAt()`) lets the collector see the
   modelled startup time of simulated runs without knowing about the simulation.

## C. Class responsibilities

| Class | Package | Responsibility |
|---|---|---|
| `MetricsCollector` | evaluation | Listener that tracks per instance up periods, runs, episodes; `workload(name, desired)`, `sampleNodes`, `nodes()`, `meanLoadImbalance()`; static `downtime` sweep. Thread-safe. |
| `WorkloadMetrics` | evaluation | Immutable result for one workload; `row()`, `header()`, `table()`. |
| `NodeMetrics` | evaluation | Immutable time-averaged node figures; `table()`. |
| `FailureScenario` | chaos | Sealed interface; six records with validation; `parse` of the text form. |
| `ChaosExperiment` | chaos | Record: id, seed, duration, scenarios. |
| `ChaosInjection` | chaos | Record of one action: time, scenario, target, detail. |
| `ChaosInjector` | chaos | Turns scenarios into simulation events; acts through `Simulation.kill`, the runner and the nodes; records injections. |

### Changed existing classes (and why)

| Class | Change | Why |
|---|---|---|
| `RunHandle` | + `default Instant readyAt()` | metrics need "ready", not just "started"; default keeps real handles unchanged |
| `SimulatedRunner` | `Handle.readyAt` is now the override; + `setExtraStartup` | StartupDelay scenario |
| `WorkerNode` | + extra usage per instance, background load, `isOverloaded`, `memoryOf`, `newestFirst`; `availableX` may be negative | ResourceSpike / NodeOverload; placement still never exceeds capacity |
| `Cluster` | + `memoryVictims(node)`, `node(id)` | simulated OOM rule (pure; the caller kills) |
| `Simulation` | Settings + `metrics`, `nodeSampleInterval`; + `metrics()`, `workloadMetrics()`, `instance()`, `kill()`, `enforceMemoryLimits()` | wiring for the collector and the injector |
| `OrchestrationService` | + collector as listener; `metrics(name)`, `chaosCrash(id, confirmed)` | live metrics and guarded real chaos in the shell |
| `Command`, `CommandParser`, `CLIApplication` | + `metrics [name]`, `chaos-crash <id> [--confirm]`, help text | shell commands |
| `SimulationCli` | options shared through one `Options` class; + `chaos` command; `simulate` also prints the metrics table | offline chaos experiments |
| `ContainerCraft` | + `chaos` sub-command and usage | entry point |

### Important methods explained
- **`MetricsCollector.apply`**: one lifecycle change → bookkeeping. Leaving RUNNING closes an up
  period. RUNNING opens one at max(now, readyAt). FAILED counts a failure, decides whether the run
  was a wasted restart, and opens an episode. STOPPING/STOPPED abandons an open episode.
- **`MetricsCollector.downtime`**: sweep line. Sort all up-period starts (+1) and ends (−1), walk
  through them in time order, and add up the time during which the count is below `desired`.
- **`ChaosInjector.schedule`**: one `switch` over the sealed scenario types (the compiler checks
  that all six are handled); each case validates its target and schedules events.
- **`Simulation.enforceMemoryLimits`**: for each node, `Cluster.memoryVictims` then `kill` each victim.
- **`OrchestrationService.chaosCrash`**: finds the instance among deployed workloads, checks it is
  running, and without confirmation only returns a description; with it, `ProcessManager.kill`.

## D/E. Code and file locations

```
src/main/java/com/containercraft/
  evaluation/MetricsCollector.java      NEW
  evaluation/WorkloadMetrics.java       NEW
  evaluation/NodeMetrics.java           NEW
  chaos/FailureScenario.java            NEW
  chaos/ChaosExperiment.java            NEW
  chaos/ChaosInjection.java             NEW
  chaos/ChaosInjector.java              NEW
  runner/RunHandle.java                 changed (readyAt)
  model/WorkerNode.java                 changed (extra/background usage, overload)
  simulation/Cluster.java, SimulatedRunner.java, Simulation.java      changed
  control/OrchestrationService.java     changed (metrics, chaosCrash)
  cli/Command.java, CommandParser.java, CLIApplication.java, SimulationCli.java   changed
  ContainerCraft.java                   changed (chaos sub-command)
src/test/java/com/containercraft/
  evaluation/MetricsCollectorTest.java  NEW (10, hand-computed known cases)
  chaos/ChaosInjectorTest.java          NEW (11)
  control/ChaosRealProcessTest.java     NEW (2, real processes)
  cli/ChaosCommandsTest.java            NEW (4)
samples/phase5-demo.txt                 NEW real-mode demo script
.gitignore                              + cc-demo5/
```

## F. Build commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
```
Compiles, runs all 209 tests, builds the jar.

## G. Test commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=MetricsCollectorTest,ChaosInjectorTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=ChaosRealProcessTest,ChaosCommandsTest"
Get-Content samples\phase5-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo5
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chaos --duration 10m --workloads 3 --instances 2 --strategy backoff --scenario crash:target=svc-1-1,at=30s --scenario random-crash:p=0.02,every=5s,from=1m,until=4m --scenario startup-delay:target=svc-2,extra=20s,from=2m,until=6m --scenario resource-spike:target=svc-3,mem=3,at=5m,for=1m --scenario node-overload:node=node-2,cpu=2500,mem=3000,at=7m,for=1m --scenario repeated-failure:target=svc-1-2,times=4,every=10s,at=8m
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chaos --workloads 1 --instances 2 --duration 15m --startup 2s --scenario repeated-failure:target=svc-1-1,times=8,every=5s,at=1m --scenario random-crash:target=svc-1,p=0.01,every=5s --compare always:delay=1s --compare backoff:initial=1s,max=30s,attempts=5 --compare circuit-breaker:threshold=3,window=60s,cooldown=30s
```

What the tests cover:
- **Metrics, known cases (hand-computed):** a crash loop that recovers (downtime exactly 10 s of
  300 s, 3 failures, 3 restarts, 2 wasted, MTTR 17 s, success 100%); a strategy that gives up
  (downtime 597 s, 1 crash-loop entry, unrecovered episode, success 0%); a pending episode; startup
  time counted as downtime; a manual stop abandons the episode and pauses observation (test renamed
  `manualStopAbandonsTheEpisodeAndPausesObservation` on 2026-12-15, plus a stop-then-start test); the downtime sweep with overlapping
  intervals and clipping; notifications out of order and duplicated; a workload deployed later
  is observed from its deploy; node averages, peak and overload share; "-" for not applicable.
- **Chaos:** crash kills the lowest running instance and the strategy restarts it (reason shows the
  chaos cause); nothing running → "nothing done", stopped workloads stay stopped; unknown targets
  rejected; random crash with p=1 hits every running instance at every tick; same seed → identical
  injections, other seed → different; startup delay affects only runs started in the window (exact
  ready times and downtime 28 s); a memory spike causes a simulated OOM of the newest instance, and
  it is placed again after the spike; node overload kills the newest instances for memory and
  blocks placement for CPU, and shows in the node overload share; repeated failure drives backoff
  into CRASH_LOOP at exactly 30/40/50 s; a mixed experiment is repeatable; all text forms and errors.
- **Real processes:** `chaosCrash` without confirmation changes nothing; with it, the process is
  ended, FAILED with the chaos reason, restarted with a new PID; metrics count 1 failure, 1 restart,
  1 episode and some downtime; unknown and stopped instances are refused. (Passed 3/3 extra runs.)
- **CLI:** parsing of `metrics` and `chaos-crash`; the `chaos` command output, repeatability, compare
  mode and error messages.

## H. Expected output

All output below was produced on Windows on 2026-12-09 by the commands in G. Copied, not edited
(the per-class timing columns of the test log are left out).

### Test run (`clean package`)
```
[INFO] Tests run: 11, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.chaos.ChaosInjectorTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.cli.ChaosCommandsTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.control.ChaosRealProcessTest
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.evaluation.MetricsCollectorTest
[INFO] Tests run: 209, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
(182 tests from Phases 1–4 + 27 new.)

### Real-mode demo (`samples/phase5-demo.txt`, shortened: deploy and status lines removed)
```
cc> chaos-crash web-1
This would forcibly end web-1 (pid 28196, launched by ContainerCraft) as a simulated crash; its restart strategy then decides what happens. Repeat with --confirm to do it.
cc> chaos-crash web-1 --confirm
chaos: ended web-1 (pid 28196)
cc> sleep 500
[event] web-1 RUNNING -> FAILED (chaos: process crash requested by user, exit code 1 after 3365ms)
[event] web-1 FAILED -> BACKOFF (always restart (exit code 1))
cc> sleep 4000
[event] web-1 BACKOFF -> RESTARTING (restart by always)
[event] web-1 RESTARTING -> RUNNING (restarted pid=26300)
cc> metrics web
metrics (each workload observed from its first start in this shell; web: 7s):
WORKLOAD        DOWNTIME    AVAIL FAILURES RESTARTS  WASTED  LOOPS     MTTR   MEDIAN RECOVERED  OPEN
web                 2.3s   71.14%        1        1       0      0        -        -  0/0    -     1
cc> chaos-crash nobody-1 --confirm
error: no deployed workload has an instance 'nobody-1'
cc> stop web
cc> chaos-crash web-2 --confirm
error: web-2 is STOPPED, not running; nothing to crash
```
The episode is OPEN: the restarted run has been up for 2 s, which is less than the 30 s stability
window, so MTTR is not known yet (`-`). After `exit`, a process check found 0 leftover `ticker.py`
processes.

### Simulation: all six scenarios, backoff, 10 minutes
```
injections (16 in total, time since start):
  +00:00:30.000  crash            svc-1-1    killed
  +00:02:00.000  startup-delay    svc-2      new runs need 20s more to become ready
  +00:02:00.000  random-crash     svc-3-1    killed (p=0.02, tick 12)
  +00:02:25.000  random-crash     svc-1-2    killed (p=0.02, tick 17)
  +00:02:30.000  random-crash     svc-2-2    killed (p=0.02, tick 18)
  +00:05:00.000  resource-spike   svc-3-1    usage +0m cpu, +2048MB mem on node-3 cpu 1000/4000m mem 3584/8192MB, 3 instances
  +00:05:00.000  resource-spike   svc-3-2    usage +0m cpu, +2048MB mem on node-4 cpu 500/2000m mem 3072/4096MB, 1 instances
  +00:06:00.000  startup-delay    svc-2      startup delay removed
  +00:06:00.000  resource-spike   svc-3      spike over
  +00:07:00.000  node-overload    node-2     background load cpu +2500m, mem +3000MB -> node-2 cpu 4000/2000m mem 6072/4096MB, 1 instances, OVERLOADED
  +00:07:00.000  node-overload    svc-1-2    oom-killed (simulated): node memory over capacity
  +00:08:00.000  node-overload    node-2     background load removed
  +00:08:00.000  repeated-failure svc-1-2    killed 1/4
  +00:08:10.000  repeated-failure svc-1-2    killed 2/4
  +00:08:20.000  repeated-failure svc-1-2    killed 3/4
  +00:08:30.000  repeated-failure svc-1-2    killed 4/4

WORKLOAD        DOWNTIME    AVAIL FAILURES RESTARTS  WASTED  LOOPS     MTTR   MEDIAN RECOVERED  OPEN
svc-1                34s   94.33%        7        7       3      0    12.3s       3s  4/4 100%     0
svc-2                25s   95.83%        1        1       0      0      23s      23s  1/1 100%     0
svc-3                 5s   99.17%        1        1       0      0       3s       3s  1/1 100%     0

NODE     MEAN-LOAD MEAN-CPU MEAN-MEM PEAK-LOAD  OVERLOADED
node-1       37.4%    37.4%    37.4%     37.5%        0.0%
node-2       77.8%    77.8%    72.6%    125.0%       10.0%
node-3       28.9%    27.0%    24.0%     62.5%        0.0%
node-4       33.1%    28.1%    31.6%     75.0%        0.0%
mean load imbalance (std dev of node loads, averaged over samples): 0.218
```

Checked by hand against the definitions:
- **svc-1:** 7 failures = 1 crash + 1 random + 1 OOM + 4 repeated. Downtime 34 s = 2 s first startup
  + 3 + 3 + 3 (three single crashes: 1 s delay + 2 s startup) + 23 s during the repeated failures.
  The repeated-failure episode lasted 40 s (backoff delays 1, 2, 4, 8 s), so
  MTTR = (3 + 3 + 3 + 40) / 4 = 12.25 s, printed as 12.3s.
  3 wasted restarts: the restarts killed again within 10 s. The last restart held.
- **svc-2:** crashed at 2:30, inside the startup-delay window, so its restart at 2:31 was ready at
  2:53. Recovery 23 s; downtime 2 s + 23 s = 25 s.
- **node-2:** CPU over capacity during the overload minute (60 of 600 samples = 10%). Memory went
  over too, so one instance (svc-1-2) was OOM-killed.

The second run of the same command was compared with `diff`: identical.

### Simulation: same chaos, three strategies (`--compare`)
```
STRATEGY                                            WORKLOAD        DOWNTIME    AVAIL FAILURES RESTARTS  WASTED  LOOPS     MTTR   MEDIAN RECOVERED  OPEN   INJECTED
always:delay=1s                                     svc-1                26s   97.11%        9        9       7      0    20.5s    20.5s  2/2 100%     0          9
backoff:initial=1s,max=30s,attempts=5               svc-1             13m57s    7.00%        7        6       5      1       3s       3s  1/2  50%     0          7
circuit-breaker:threshold=3,window=60s,cooldown=30s svc-1              3m10s   78.89%        9        9       7      6    1m37s    1m37s  2/2 100%     0          9
```
What this one experiment shows (one seed, one scenario; no general claim):
- **always** restarted after every kill. It had the least downtime but 7 wasted restarts.
- **backoff (5 attempts)** used up its restart attempts and gave up: 1 crash-loop entry and an
  unrecovered episode. Because one of the two desired instances stayed down for the rest of the
  15 min, availability is 7% under the strict "fewer than desired" definition.
- **circuit-breaker** entered CRASH_LOOP 6 times (it waits there while the circuit is open; with
  the default `maxOpen=0` it never gives up for good) and recovered both episodes, but slowly
  (MTTR 1m37s).
- In this scenario the fault keeps coming back. A strategy that gives up looks worst here, but it
  would protect a system in which restarts are expensive. Weighing such trade-offs is Phase 7.

The same command run twice gave identical output (`diff`).

## I. Common errors and debugging

| Symptom | Cause / fix |
|---|---|
| `chaos: unknown target 'x'` | Use a deployed workload (`svc-1`) or instance (`svc-1-2`) name. Workloads are `svc-1..svc-N`. |
| `startup-delay needs a workload name as target` | StartupDelay applies to a workload's future runs; give `svc-1`, not `svc-1-1`. |
| `resource-spike ... one of them > 1` | The factors multiply the request; give `cpu=2` and/or `mem=3`. |
| Availability looks very low while most instances run | Degraded counts as downtime: any time with fewer up than desired. Check LOOPS / OPEN for an instance that gave up. |
| MTTR shows `-` | No episode has recovered yet: recovery needs 30 s of stable running. |
| `chaos-crash` printed a message but nothing happened | It needs `--confirm`. |
| `error: x is STOPPED, not running; nothing to crash` | Only running instances can be chaos-crashed. |
| INJECTED differs between strategies | The injector only hits running instances; that depends on the strategy. |

## J. Completion checklist
- [x] MetricsCollector: downtime, availability, failures, restarts, wasted restarts, crash-loop
      entries, MTTR, median recovery, recovery success rate; node utilization over time
- [x] Metric definitions fixed and documented; verified with hand-computed known cases
- [x] ChaosInjector with ProcessCrash, RandomCrash, StartupDelay, ResourceSpike, NodeOverload, RepeatedFailure
- [x] Configurable experiments: type, target, probability, duration, seed, failure time; repeatable
- [x] Never touches arbitrary processes: simulation only, plus one confirmed shell command for
      instances ContainerCraft launched
- [x] Real-mode metrics (`metrics`) and chaos (`chaos-crash --confirm`) in the shell
- [x] 27 new tests; full build 209/209 on Windows
- [x] Demos run from the jar; outputs above
- [x] Status updated in CLAUDE.md and README.md

### Known limitations
- Metrics live in memory: real-mode metrics cover only the current shell session (Phase 6's event
  log will make them recomputable).
- Episodes are per instance, not per workload; incidents (groups of related failures) are Phase 6.
- The desired count is read at report time; scaling during the window is not tracked.
- Only ProcessCrash exists for real processes; the other scenarios are simulation-only by design.
- The simulated OOM rule is simple (newest first), not a model of a real kernel.

### Thread-safety notes
- `MetricsCollector` methods are `synchronized`. It takes instance locks only while holding its own
  lock. The ProcessManager never calls listeners while holding an instance lock, so no lock cycle is
  possible.
- `ChaosInjector`, `Simulation` and `WorkerNode` are single-threaded (simulation thread only).
- `chaosCrash` reads the instance state under the instance lock, then calls `ProcessManager.kill`
  outside it (kill takes the lock itself and does not block).
