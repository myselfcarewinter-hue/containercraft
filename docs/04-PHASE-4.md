# Phase 4 — Virtual Clock, Discrete-Event Simulation, Simulated Runner, Nodes and Schedulers

## A. Objective

Run workloads **without real processes**, on a **virtual clock**, so that experiments are fast,
large and exactly repeatable. Phase 4 adds:

1. `VirtualClock` + `SimulationEngine`: a single-threaded discrete-event simulator (decision 7).
2. `SimulatedRunner`: a `WorkloadRunner` that starts virtual workloads, with startup time, runtime,
   failures (seeded randomness) and CPU/memory **estimates** (spec Module B).
3. `WorkerNode`: 3–5 logical worker nodes with capacity, estimated usage, assigned instances and
   health (spec Module F).
4. `Scheduler` with `RoundRobinScheduler`, `LeastLoadedScheduler` and `BinPackingScheduler`, plus a
   comparison of the three by utilization, load imbalance, placement success rate and scheduling time.
5. Two offline commands: `simulate` and `compare-schedulers` (decision 1: offline tasks are one-shot).

Phase 4 does **not** contain chaos scenarios or MetricsCollector (downtime, MTTR) — Phase 5 — nor
the event log or incident replay — Phase 6.

## B. Architecture

The most important idea: **the simulation reuses the real recovery code.** Phase 3 talks to the
outside world through three interfaces only. Phase 4 supplies a simulated version of each:

| Seam (interface)  | Real mode (Phase 1–3)      | Simulation (Phase 4)    |
|-------------------|----------------------------|-------------------------|
| `WorkloadRunner`  | `OsProcessRunner`          | `SimulatedRunner`       |
| `TimeProvider`    | system clock               | `VirtualClock`          |
| `TaskScheduler`   | `RealTaskScheduler` thread | `SimulationEngine`      |

`ProcessManager`, `RecoveryManager`, the four restart strategies, the lifecycle state machine and
`ReconciliationEngine` run **unchanged** in the simulation. So when the simulator shows "backoff gives
up after 4 attempts", that is the decision the real supervisor makes under the same failures. No
Phase 1–3 class had to change for this.

```
                       Simulation (facade)
                              |
     +------------------------+-----------------------------+
     |                        |                             |
ProcessRegistry     ProcessManager --------------> SimulatedRunner ---> Cluster ---> Scheduler
     |              (VirtualClock)                     |                  |       (round-robin /
RecoveryManager ----------+                            |              WorkerNode   least-loaded /
ReconciliationEngine -----+--> SimulationEngine <------+              x 3..5      bin-packing)
                               (priority queue of events, VirtualClock)
```

### How the discrete-event engine works

- Every future action is an entry `(time, sequence number, action)` in a priority queue.
- `runUntil(end)` takes the earliest entry, moves the virtual clock to its time and runs it; the
  action may schedule new entries. Equal times run in scheduling order (sequence number), so the same
  input always gives the same order.
- No threads, no `sleep`. 30 minutes of 10,000 instances ran in about 2 seconds of real time (see H).
- The engine may only be used from the thread that created it; other threads get an exception.

### Life of one simulated run

```
start --(startupTime)--> ready --(time to failure from the FailureModel | job runtime)--> exit
```

1. `SimulatedRunner.start` asks the `Cluster` for a node. The cluster asks the `Scheduler`.
   **No room → `LaunchException`**, which the Phase 3 code already treats as a failed start
   (FAILED → restart strategy → retry later, when a node may have room).
2. The workload's `FailureModel` draws when this run will crash. The random generator is seeded from
   **(simulation seed, instance id, run number)**, so "run 3 of api-2" always gets the same draw,
   even if another strategy makes it happen at a different time. This keeps comparisons fair (Phase 6).
3. The exit is **one event** in the engine. When it fires, the node's resources are released first,
   then the exit future completes and the ProcessManager moves the instance to FAILED or EXITED,
   exactly as for a real process.

### Failure models

| Text form                         | Meaning |
|-----------------------------------|---------|
| `none`                            | never fails |
| `random:mttf=2m`                  | each run fails after a random time, average 2 min (exponential distribution, seeded) |
| `crash-loop:after=3s,until=5m`    | until 5 min after the start, every run fails 3 s after becoming ready; then the fault is gone |

The crash-loop model is the "fault lasts T seconds" model from risk B1, which Phase 6 replay will use.

### Schedulers

All three treat capacity as a **hard limit** (a node takes an instance only if it is healthy and has
enough free CPU *and* memory). They differ only in *which* eligible node they choose:

| Scheduler     | Rule | Good at | Weak at |
|---------------|------|---------|---------|
| round-robin   | next node in turn that fits | simple, same instance count everywhere | ignores instance size |
| least-loaded  | the node with the lowest load (fuller of CPU% and memory%) | even load | spreads free space thin, so a large instance may not fit anywhere |
| bin-packing   | best fit: the node with the least room left after placing | keeps large free blocks, keeps nodes empty | very uneven load |

If no node fits, the result is empty and the instance is **reported as not placed** (counted as a
rejection, and shown in the lifecycle reason `launch failed: no node can fit ...`).

### Design decisions taken in this phase

1. **Reuse, not re-implement.** The simulation drives the real ProcessManager/RecoveryManager/
   ReconciliationEngine through the existing interfaces (above). No duplicated "simulated recovery".
2. **Node class in `model`** (`model/WorkerNode.java`, as in the spec's package layout). The spec also
   lists `simulation/SimulatedNode`; one class is enough, so there is no second node class.
3. **`SimulatedWorkload` = the behaviour description** (startup time, failure model, runtime, exit
   code), the name the spec layout uses.
4. **Estimated usage = the resource request.** A run "uses" exactly what its `ResourceConfig` asks
   for. This is a model, labelled "simulated estimates, not real hardware" in every output. Phase 5's
   ResourceSpike will change usage.
5. **Simulated stop is instant**; the grace period is not modelled. `kill()` reports exit code 137.
6. **No health monitor in the simulation**: a simulated crash is seen at once through its exit event.
7. **Scheduling time is the only real measurement** (wall-clock nanoseconds of the scheduler code).
   It varies slightly between runs; everything else is identical for the same seed.
8. **Offline commands, not shell commands** (decision 1): a simulation starts nothing real, so it
   needs no supervising shell.

## C. Class responsibilities

| Class | Package | Responsibility |
|---|---|---|
| `VirtualClock` | simulation | `TimeProvider` whose time only moves when the engine moves it. Knows its start, so it can report elapsed virtual time. |
| `SimulationEngine` | simulation | `TaskScheduler` built on a priority queue of events; `runUntil`, `runFor`, `schedule`, `scheduleAt`, `scheduleRepeating`; single-thread check. |
| `FailureModel` | simulation | Sealed interface: `None`, `RandomFailure(mttf)`, `CrashLoop(after, until)`; `parse` of the text form. |
| `SimulatedWorkload` | simulation | Record: startup time, failure model, optional job runtime, failure exit code. `service(...)`, `job(...)`, `STABLE`. |
| `SimulatedRunner` | simulation | `WorkloadRunner` for virtual runs: places on a node, draws the exit time, schedules it; per-run seeded randomness. Inner class `Handle` (a `RunHandle`) with `fail(code)` for Phase 5 chaos, `node()`, `readyAt()`, `isReady()`. |
| `Cluster` | simulation | Nodes + scheduler: `place`, `release`, `nodeOf`; counts attempts/rejections; times decisions; mean load and load imbalance. |
| `Simulation` | simulation | Facade: builds the whole simulated environment around the real Phase 2–3 classes; `deploy`, `stop`, `runFor`, `timeline`, `instances`, `summary`. |
| `SimulationSummary` | simulation | Immutable numbers of one run plus `format()` for the CLI. |
| `SchedulerComparison` | simulation | Same nodes + same requests for every scheduler; utilization, imbalance, spread, success rate, time per decision; text table. |
| `WorkerNode` | model | Logical node: id, CPU/memory capacity, estimated usage (running sums), assigned instances, health; `canFit`, `place`, `release`, `load`. |
| `Scheduler` | scheduler | Strategy interface: `select(nodes, request) -> Optional<WorkerNode>`. |
| `RoundRobinScheduler`, `LeastLoadedScheduler`, `BinPackingScheduler` | scheduler | The three placement rules above. |
| `SchedulerFactory` | scheduler | Name → fresh scheduler object (round-robin keeps state, so never share one). |
| `SimulationCli` | cli | The `simulate` and `compare-schedulers` commands: options, output. |

### Important methods explained

- **`SimulationEngine.runUntil(end)`** — the main loop: "while the earliest event is not after `end`:
  take it, move the clock to it, run it". Cancelled events are skipped. Afterwards the clock is set to
  `end`, so `runFor(10m)` always ends exactly 10 virtual minutes later.
- **`SimulationEngine.scheduleRepeating`** — the repeating task schedules its next run *before* running
  its body, so the body can cancel it. Used by the reconciliation loop (every 5 virtual seconds).
- **`SimulatedRunner.start`** — place → pick behaviour → seed this run's generator → compute the exit
  time (crash or job end, whichever is first) → schedule one exit event → return the handle.
- **`SimulatedRunner.Handle.end`** — the one place a run ends: cancel the planned exit, free the node,
  then complete the exit future (which runs the ProcessManager callback immediately). Idempotent.
- **`SimulatedRunner.runSeed`** — mixes seed, instance id and run number into one 64-bit seed
  (`String.hashCode` is the same on every JVM).
- **`Cluster.place`** — asks the scheduler, times the decision, records the placement or the rejection.
- **`BinPackingScheduler.select`** — for each node that fits, "room left" = free CPU fraction + free
  memory fraction after placing; the smallest wins.
- **`Simulation.deploy`** — validates the restart strategy (same check as real deploy), registers the
  workload, starts `desiredInstances` instances, exactly like `OrchestrationService.deploy`.

## D/E. Code and file locations

```
src/main/java/com/containercraft/
  simulation/VirtualClock.java          NEW
  simulation/SimulationEngine.java      NEW
  simulation/FailureModel.java          NEW
  simulation/SimulatedWorkload.java     NEW
  simulation/SimulatedRunner.java       NEW
  simulation/Cluster.java               NEW
  simulation/Simulation.java            NEW
  simulation/SimulationSummary.java     NEW
  simulation/SchedulerComparison.java   NEW
  model/WorkerNode.java                 NEW
  scheduler/Scheduler.java              NEW
  scheduler/RoundRobinScheduler.java    NEW
  scheduler/LeastLoadedScheduler.java   NEW
  scheduler/BinPackingScheduler.java    NEW
  scheduler/SchedulerFactory.java       NEW
  cli/SimulationCli.java                NEW
  ContainerCraft.java                   changed: two new sub-commands + usage text
src/test/java/com/containercraft/
  simulation/SimulationEngineTest.java     NEW (9)
  simulation/SimulatedRunnerTest.java      NEW (10)
  simulation/SimulationTest.java           NEW (8, real recovery code on virtual time)
  simulation/SchedulerComparisonTest.java  NEW (5, includes the two CLI commands)
  scheduler/SchedulerTest.java             NEW (6)
```

The only existing file changed is `ContainerCraft.java` (two `case` lines and the usage text), to make
the new commands reachable. The drafts in `drafts/phase2-plus/simulation/` were read for ideas; the
Phase 4 code was written fresh, and those draft files are now superseded.

## F. Build commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
```

Compiles, runs all 182 tests, builds `target\containercraft-0.1.0-SNAPSHOT.jar`.

## G. Test commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=SimulationEngineTest+SimulatedRunnerTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=SimulationTest+SchedulerTest+SchedulerComparisonTest"
java -jar target\containercraft-0.1.0-SNAPSHOT.jar simulate
java -jar target\containercraft-0.1.0-SNAPSHOT.jar simulate --workloads 1 --instances 1 --failure crash-loop:after=3s,until=2m --startup 1s --duration 5m --strategy always:delay=1s --timeline 0
java -jar target\containercraft-0.1.0-SNAPSHOT.jar simulate --workloads 1 --instances 1 --failure crash-loop:after=3s,until=2m --startup 1s --duration 5m --strategy backoff:initial=1s,attempts=4 --timeline 0
java -jar target\containercraft-0.1.0-SNAPSHOT.jar simulate --workloads 100 --instances 100 --nodes 5 --node-cpu 2000000 --node-mem 4000000 --duration 30m --failure random:mttf=10m --timeline 3
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare-schedulers
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare-schedulers --requests 14
```

What the tests cover:

- **Engine:** time order, ties in scheduling order, nested scheduling, cancel (twice is harmless),
  repeating tasks (and self-cancel), past times mean "now", time never goes backwards, 360,000 events
  in one virtual hour, refusal from another thread.
- **Runner:** placement and honest "simulated" handle (no PID/logs/snapshot); no room → `LaunchException`
  and room again after a stop; exact crash time = startup + time to failure; job ends with exit 0;
  stop cancels the planned crash and is marked requested; kill (137) and chaos `fail` are failures;
  seeded draws repeat for the same (seed, instance, run) and differ otherwise; the random model's mean
  is close to its mttf (20,000 draws); failure-model parsing and errors; `close()`.
- **Simulation (real recovery code on virtual time):** restart after the exact strategy delay and
  stability after the fault ends; backoff gives up into CRASH_LOOP and reconciliation does **not**
  create replacements; a manual stop is never restarted and frees the nodes; same seed → identical
  timeline, different seed → different; an instance that does not fit fails to launch and is placed
  once a node frees up; round-robin vs bin-packing placements; **10,000 instances** without a thread
  each; summary numbers are consistent.
- **Schedulers:** node bookkeeping; round-robin turns and skipping; least-loaded choice and ties;
  best-fit choice that keeps a large block free; every scheduler reports "nothing fits"; factory.
- **Comparison and CLI:** repeatable requests; same requests for each scheduler, numbers add up,
  templates untouched, placements deterministic; both commands print their tables and reject bad
  options with exit code 2.

## H. Expected output

All output below was produced on Windows on 2026-12-09 by the commands in G. Copied, not edited.

### Test run (`clean package`)

```
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.scheduler.SchedulerTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.simulation.SchedulerComparisonTest
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.simulation.SimulatedRunnerTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.simulation.SimulationEngineTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.simulation.SimulationTest
[INFO] Tests run: 182, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
(144 tests from Phases 1–3 + 38 new. The per-class "Time elapsed" columns are left out.)

### `simulate` (defaults: seed 42, 4 nodes, least-loaded, 3 workloads × 2, backoff, random:mttf=2m, 10 min)

```
[simulation] 3 workloads x 2 instances, failure random:mttf=2m, startup 2s, strategy backoff
[simulation] virtual time; CPU/memory are simulated estimates, not measurements

timeline (first 30 lifecycle changes, time since start):
  +00:00:00.000  svc-1-1    PENDING    -> STARTING   deploy
  +00:00:00.000  svc-1-1    STARTING   -> RUNNING    started [node-1]
  +00:00:00.000  svc-1-2    PENDING    -> STARTING   deploy
  +00:00:00.000  svc-1-2    STARTING   -> RUNNING    started [node-2]
  ...
  +00:00:14.927  svc-3-2    RUNNING    -> FAILED     exit code 1 after 14927ms
  +00:00:14.927  svc-3-2    FAILED     -> BACKOFF    backoff attempt 1/5, delay 1s
  +00:00:15.927  svc-3-2    BACKOFF    -> RESTARTING restart by backoff
  +00:00:15.927  svc-3-2    RESTARTING -> RUNNING    restarted [node-4]
  ...
  ... 112 more

simulated time   10m (virtual), real time 22 ms, 218 events
seed 42, scheduler least-loaded, 3 workloads, 6 instances
failures 33, normal exits 0, automatic restarts 32, crash-loop entries 0
placements: 38 attempts, 0 rejected (no node had room)
final states: RUNNING=5 BACKOFF=1
nodes (simulated estimates, not real hardware):
  node-1 cpu 1500/4000m mem 3072/8192MB, 1 instances
  node-2 cpu 1500/2000m mem 3072/4096MB, 1 instances
  node-3 cpu 500/4000m mem 512/8192MB, 2 instances
  node-4 cpu 500/2000m mem 1024/4096MB, 1 instances
mean node load 37.5%, load imbalance (std dev) 0.234

INSTANCE     STATE        RUNS RESTARTS  STRATEGY
svc-1-1      RUNNING         9        8  attempt 1/5
svc-1-2      RUNNING         5        4  attempt 1/5
svc-2-1      RUNNING         9        8  attempt 1/5
svc-2-2      RUNNING         6        5  attempt 1/5
svc-3-1      BACKOFF         4        3  attempt 1/5
svc-3-2      RUNNING         5        4  attempt 3/5
```
(Middle timeline lines shortened with `...` here; the command prints all 30.) Running the same
command again in a new JVM printed identical output except the "real time" figure; this was checked
with `diff`.

Note: the attempt counter often shows 1/5 because backoff resets after 30 s of stable running.

### Same fault, two strategies (`crash-loop:after=3s,until=2m`, 5 min)

| | `always:delay=1s` | `backoff:initial=1s,attempts=4` |
|---|---|---|
| failures | 24 | 5 |
| automatic restarts | 24 | 4 |
| final state | RUNNING (recovered after the fault ended at 2 min) | CRASH_LOOP (gave up after 4 attempts, before the fault ended) |
| events | 132 | 74 |

(Numbers copied from the two summaries.) This is the kind of trade-off later phases will measure:
`always` keeps trying and recovers by itself once the fault is gone, but restarts 24 times; `backoff`
stops wasting restarts but needs a manual `restart`. Which is "better" depends on metrics defined in
Phase 5, so no conclusion is drawn here.

### Scale: 10,000 instances (100 × 100, 5 large nodes, 30 min, random:mttf=10m)

```
simulated time   30m (virtual), real time 1814 ms, 89039 events
seed 42, scheduler least-loaded, 100 workloads, 10000 instances
failures 29568, normal exits 0, automatic restarts 29543, crash-loop entries 0
placements: 39543 attempts, 0 rejected (no node had room)
final states: RUNNING=9975 BACKOFF=25
nodes (simulated estimates, not real hardware):
  node-1 cpu 1346750/2000000m mem 2159360/4000000MB, 1965 instances
  node-2 cpu 1347500/2000000m mem 2164224/4000000MB, 1999 instances
  node-3 cpu 1347250/2000000m mem 2132224/4000000MB, 2045 instances
  node-4 cpu 1347000/2000000m mem 2138624/4000000MB, 1964 instances
  node-5 cpu 1347250/2000000m mem 2136320/4000000MB, 2002 instances
mean node load 67.4%, load imbalance (std dev) 0.000
138219 timeline entries not kept (limit reached)
```
30 virtual minutes of 10,000 instances took 1.8 s of real time with no thread per workload. (The
node sizes are deliberately huge for this run; with the default nodes, 10,000 instances simply do
not fit, and the run correctly reports almost all placements as rejected.)

### `compare-schedulers` (default: 4 nodes, 12 requests = 75% of total CPU, seed 42)

```
[compare-schedulers] 4 nodes (cpu 12000m, mem 24576MB in total), 12 requests (cpu 9000m, mem 16896MB in total), seed 42
SCHEDULER       PLACED   SUCCESS  CPU-USE  MEM-USE  IMBALANCE   SPREAD   TIME/DEC
round-robin     12/12     100.0%    79.7%    72.7%      0.248    62.5%     5.90us
least-loaded    12/12     100.0%    76.6%    68.0%      0.068    18.8%     4.78us
bin-packing     12/12     100.0%    81.3%    75.0%      0.325    75.0%    10.81us
```
(followed by the per-node lines for each scheduler.)

### `compare-schedulers --requests 14` (about 92% of total CPU)

```
round-robin     14/14     100.0%    92.2%    83.6%      0.052    12.5%     2.84us
least-loaded    13/14      92.9%    79.7%    69.5%      0.052    12.5%    10.62us
bin-packing     14/14     100.0%    93.8%    85.9%      0.108    25.0%     6.51us
```

What these two real runs show (for this seed and node set only):
- Under normal load, **least-loaded** gives the most even nodes (imbalance 0.068) and
  **bin-packing** the most uneven (0.325), as its design predicts.
- Near capacity, least-loaded was the only one that **could not place** one request: it had spread
  the free space over all nodes so no single node had room for it.
- TIME/DEC is a few microseconds for all three and changes from run to run (JIT warm-up); with 4 nodes
  the difference is not meaningful.

These are results of one seed. Phase 7/8 experiments should repeat them over many seeds before any
general claim is made.

### How it was verified
- `clean package`: 182 tests, 0 failures.
- Every command in G was run from the built jar; the output above is copied from those runs.
- The default `simulate` was run twice in separate JVMs and compared with `diff`: identical apart from
  "real time".
- `simulate --scheduler nope` printed `simulate: unknown scheduler 'nope' (choose one of round-robin,
  least-loaded, bin-packing)` and exited with code 2.

## I. Common errors and debugging

| Symptom | Cause / fix |
|---|---|
| `IllegalStateException: SimulationEngine is single-threaded` | The engine (or the `Simulation`) was used from another thread. Create and run it on one thread. |
| Almost all placements rejected, everything in CRASH_LOOP | The nodes are too small for the workloads. Use more nodes, or `--node-cpu` / `--node-mem`. |
| `launch failed: no node can fit ...` in the timeline | Expected when the cluster is full; the strategy retries, and the launch succeeds once room frees up. |
| Two runs give different timelines | Different seed or options. Only "real time" and TIME/DEC may differ for identical options. |
| `simulate: unknown restart strategy` | Same strategy syntax as the shell: `always`, `on-failure`, `backoff:...`, `circuit-breaker:...`. |
| `crash-loop needs after=<duration>,until=<duration>` | Both parameters are required, e.g. `crash-loop:after=3s,until=5m`. |
| Strategy column shows `attempt 1/5` after many restarts | Backoff resets after a stable run (`reset=30s`); this is correct. |

## J. Completion checklist

- [x] `VirtualClock` (TimeProvider) and `SimulationEngine` (TaskScheduler), deterministic, single-threaded
- [x] `SimulatedRunner` implements the same `WorkloadRunner` interface; startup time, runtime, failure,
      restart behaviour, CPU/memory estimates, node capacity; seeded randomness
- [x] Large numbers of virtual workloads without a thread each (10,000 tested)
- [x] 3–5 logical worker nodes with id, capacity, estimated usage, assigned workloads, health
- [x] `Scheduler` interface with round-robin, least-loaded and bin-packing; unplaceable workloads reported
- [x] Comparison by utilization, load imbalance, placement success rate and scheduling time
- [x] Real Phase 3 recovery code runs unchanged inside the simulation
- [x] Simulated values labelled as estimates in every output
- [x] Unit tests (38 new); full build 182/182 on Windows
- [x] `simulate` and `compare-schedulers` commands run from the jar
- [x] Status updated in CLAUDE.md and README.md

### Known limitations
- Estimated usage equals the resource request (no usage variation yet; Phase 5 ResourceSpike).
- A simulated stop is instant (no grace period); there are no health checks in the simulation.
- Node failure (taking down every instance on a node) is not modelled yet; `setHealthy(false)` only
  stops new placements.
- The simulation is offline (one-shot commands); it is not connected to the interactive shell.
- Scheduler comparison is static placement (no instances leave), with one seed per run.

### Thread-safety notes
- Simulation classes (`SimulationEngine`, `SimulatedRunner`, `Cluster`, `WorkerNode`) are **not**
  thread-safe by design; the engine enforces single-thread use.
- The reused Phase 2–3 classes keep their locks (`synchronized(instance)`, `Workload.lock()`); on one
  thread these locks are always free, so they cost little and change nothing.
- Exit callbacks run synchronously inside the engine loop (the simulated exit future completes on the
  simulation thread); this is why `Handle.end` frees node resources before completing the future.
