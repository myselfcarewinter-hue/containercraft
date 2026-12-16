# Phase 6 — Events, Append-Only Event Log, Incidents and Incident Replay

## A. Objective

1. **Events (spec Module H).** Every lifecycle change, user action and chaos injection becomes an
   immutable `DomainEvent`. Events are delivered to listeners (`EventPublisher`) and written to an
   **append-only JSON Lines event log** with a sequence number and a CRC32 per line (decision 9).
   The log recovers from an interrupted write and refuses real damage.
2. **The log is the source of truth (decision 2).** Instance states can be rebuilt from it
   (`StateProjection`), and incidents are computed from it, not stored separately.
3. **Incidents (spec Module I).** `IncidentManager` groups related failures into incidents with all
   the fields the spec asks for, and tells a single failure, repeated failures and a crash loop apart.
4. **Incident replay (spec Module J, risk B1).** `IncidentReplayEngine` extracts the *outside failure
   conditions* of a recorded incident and replays them in the simulation. It runs them under the
   recorded strategy, checks that this replay matches the recording (risk B9), then runs them under
   other strategies. Each strategy makes its own decisions (decision 8); old restart decisions are
   never replayed.

Not in Phase 6: the PolicyEvaluator, CSV/JSON reports and the RecommendationEngine (Phase 7). The
replay table is the raw comparison those will build on.

## B. Architecture

```
 real mode                                                 simulation
 ProcessManager --InstanceListener--> LifecycleEventBridge <-- ProcessManager (same class)
 OrchestrationService (user actions) ----+       |          +-- Simulation (deploy/stop), ChaosInjector
                                         v       v          v
                                   EventPublisher (synchronized: one global order)
                                         |                          |
                                   EventRecorder               InMemoryEventStore --(--save-events)--+
                                         |                                                           |
                                         v                                                           v
                                <data>/events.jsonl  (seq + CRC32, fsync per event)        <file>.jsonl
                                         |
               +-------------------------+--------------------------+
               v                         v                          v
        StateProjection          IncidentManager  ------------> IncidentReplayEngine
     (instance states)        (incidents INC-001...)     failure model -> fresh Simulation per strategy
                                                         -> IncidentManager on the replay's own events
```

### Event flow
- **Lifecycle events.** `LifecycleEventBridge` is an `InstanceListener` (Adapter pattern). Phase 5
  found that notifications can arrive out of order, so the bridge does not convert the change it is
  handed. It reads the instance's own history and publishes every change after the last one it
  published. Result: each change becomes exactly one event, and the events of an instance are in true
  order. The event type follows the transition, e.g. RESTARTING -> RUNNING is `RESTART_COMPLETED`.
- **Workload events** (`WORKLOAD_CREATED`, `_RESTORED`, `_STOPPED`, `_STARTED`, `_RESTARTED`,
  `_SCALED`, `_REMOVED`, `STRATEGY_CHANGED`) carry the configuration (instances, strategy, command,
  cpu, memory, health). The incidents use it for "applied restart strategy" and "desired count", and
  the replay uses it to recreate the workload.
- **Chaos events** (`CHAOS_INJECTED`, `RESOURCE_SPIKE`, `NODE_OVERLOADED`) carry the experiment id.
  In the simulation every event of an experiment carries it, e.g. `chaos-42`.
- **`SIMULATION_ENDED`** is written last when a simulation's events are saved. Without it, a reader
  would only know the run up to its last lifecycle change.
- **Ids:** UUIDs in real mode; `sim-1, sim-2, ...` in the simulation, so the same seed gives the
  same events byte for byte.

### The log format
One line per event, LF line endings, UTF-8:
```
{"seq":28,"crc":"7ac78cdb","event":{"v":1,"id":"f3384ffa-...","type":"PROCESS_STOPPING","at":"2026-12-09T16:19:40.650279700Z","workload":"web","instance":"web-1","data":{"from":"RUNNING","reason":"shutdown","to":"STOPPING"}}}
```
| Part | Rule |
|---|---|
| `seq` | 1, 2, 3, ... with no gaps. **This is the order**; timestamps are only information. |
| `crc` | CRC32 (8 hex digits) of the exact UTF-8 bytes of the `event` object as written. |
| `v` | event schema version. A newer version is refused with a clear message; unknown `data` keys are kept. |
| `data` | text values: `from`, `to`, `reason`, plus `exitCode` (crash/exit), `pid` and `readyAt` (start), `node` (simulation), configuration (workload events), `scenario`/`detail` (chaos). |

**Recovery rules.** A crash or power cut during an append can only damage the **last** line. Either
it has no newline yet, or its bytes do not match the CRC. On startup the log is cut back to the end
of the last good line, and the shell reports it as a restore warning. A bad line **before** the last
one cannot come from an interrupted append; it is real damage. ContainerCraft then refuses to start
and leaves the file untouched, because silently dropping history would break decision 2. Real mode
forces every append to disk (`FileChannel.force`).

### Decision 2 in practice
| File | Role |
|---|---|
| `events.jsonl` | source of truth: everything that happened |
| `workloads.json` | user input (configs), kept separately as decided in Phase 2 |
| `process-records.json` | a snapshot for restore: PID + start time to find orphan processes. Its states can be recomputed from the log (`StateProjection`, tested against the live instances) |
| incidents | **not stored**: computed from the log on every request. Ids follow log order, so they stay stable as the log grows |

### Incident rules (per workload)
1. A **failure** (`PROCESS_CRASHED`, or `HEALTH_CHECK_FAILED`) opens an incident if the workload has
   none open. A crash of an instance that is already UNHEALTHY is the same problem and is not
   counted twice.
2. Later failures of any instance of that workload join it.
3. **RESOLVED** when every failed instance is up (RUNNING and ready) and no new failure comes within
   the **stability window** (30 s, the same window as the Phase 5 metrics). The end is the moment the
   last one came up, and recovery duration = end − start.
4. A **stop** of one of its instances while it is open counts two ways. If all its instances were
   already up, it is RESOLVED, and the end reason records the stop. Otherwise it is **ABANDONED**. A
   stop is either STOPPING, or BACKOFF/CRASH_LOOP/FAILED going straight to STOPPED (see I).
5. Otherwise **OPEN**: still failing, waiting in CRASH_LOOP, or not yet stable for 30 s.
6. Kind: 1 failure = `SINGLE_FAILURE`; more = `REPEATED_FAILURE`; any CRASH_LOOP entry = `CRASH_LOOP`.
7. **Supervisor restarted** (added 2026-12-15): `WORKLOAD_RESTORED` means a new supervisor run. If the
   last run was killed (no "shutdown" stops in the log), its instances still looked up and its incident
   stayed open for ever. One stale "up" instance then hid all later downtime ("recorded downtime 0ms").
   On a restore, an open incident ends like a stop (rule 4, reason "supervisor restarted"). Every instance
   still up is closed at that moment. The time between the kill and the restore still counts as up,
   because nothing was watching then.
8. A `PROCESS_STARTING` inside an open incident is a person's start (automatic restarts go through
   RESTARTING), e.g. Start after a crash loop. It is stored as `Incident.manualStarts` (added 2026-12-15).

Incident fields (spec Module I): id, workload, start, end, cause (category + recorded reason),
failure event ids, recovery event ids, applied strategy, restart attempts, downtime (fewer ready
than desired, same sweep as the metrics), recovery duration and experiment id. Also stored: status,
kind, instances, failures, crash-loop entries, and the data the replay needs (every failure with
how long its run had been up, and the median startup time).

### Replay: the failure model (risk B1)
A real crash records *when* a process died, not *why*. So the engine replays the conditions, and
which conditions depends on the recorded cause:

| Recorded cause | Failure model | Why |
|---|---|---|
| `chaos`, `oom (simulated)` | **External kills** at the recorded times (after a lead-in), through `Simulation.kill`, i.e. the same path as the chaos injector. A kill hits only if the instance has a live run at that moment. | Something outside the process ended it at those moments. |
| anything else (exit code, health, launch failure) | **Uptime model**: the first failure at the recorded offset; then each run that becomes ready while the fault lasts fails after the **median uptime** of the recorded restarted runs. The fault lasts from the first to the last recorded failure. If the incident never recovered (OPEN/ABANDONED), the fault is assumed to persist. | The process fails by itself some time after it starts. |

**Common rules.**
- The workload's desired instances, resources and startup time (median launch-to-ready time from
  the log) are recreated. Instances that did not fail stay healthy.
- The simulation starts healthy, and the first failure comes after startup + 10 s (the lead-in).
- Length: a fault that ended gets the fault time + 5 min, so slow strategies can recover. A fault
  that never ended gets the same observation window as the recording (capped at 1 h). That keeps
  downtime comparable; a longer window would only add downtime.
- One big node: replay is about restarts, not placement.
- Manual starts (rule 8) are repeated at the same offsets through `Simulation.start`. A person's
  action is an outside condition, not a restart decision. Without this, a crash loop that someone
  started again by hand was replayed with half the failures ("2 of 5 checks differ"; found by the
  GUI hand test on 2026-12-15).

**Fidelity check (risk B9).** The replay with the recorded strategy is compared with the recording:
- failures and restarts must be within 1;
- the final status must be the same;
- downtime and recovery must each be within 20 % or 2 s.

The report prints each check.

**A root cause found while testing the replay.** The first version used only the uptime model. On a
chaos incident (repeated kills every 5 s) it reproduced failures and restarts, but recovery came out
as 17 s against the recorded 25 s ("1 of 4 checks differ"). The reason: those kills came from outside
at fixed times. One of them hit a run that was still starting, which "fails N s after becoming ready"
cannot express. External kills are now replayed as kills at the recorded times, and the same
incident reproduces exactly (section H). Process crashes keep the uptime model.

## C. Class responsibilities

| Class | Package | Responsibility |
|---|---|---|
| `EventType` | events | All event kinds; `forTransition(from, to)`; `isLifecycle()` |
| `DomainEvent` | events | Immutable record: id, type, time, workload, instance, experiment, data (sorted, unmodifiable) |
| `EventListener` / `EventPublisher` | events | Observer pattern; `publish` is synchronized (one global order); a failing listener does not stop the others |
| `EventLog` | events | Append-only file: `append` (seq, CRC, optional fsync), `recover`, `readAll`, static `read` (read-only, offline) |
| `CorruptEventLogException` | events | Damage that is not an interrupted last write |
| `EventRecorder` | events | Listener that appends to the log; a write error is reported, counted, and does not stop supervision |
| `InMemoryEventStore` | events | Listener keeping events in memory (simulation, tests); `writeTo` saves them as a log |
| `LifecycleEventBridge` | events | InstanceListener → events in true order, exactly once |
| `StateProjection` | events | Rebuilds every instance's state, runs, restarts, last exit code from events |
| `Incident` | model | Immutable incident record (+ `Status`, `Kind`, `FailurePoint`) |
| `IncidentManager` | incident | Pure projection: events + "now" → incidents; `find`, `timeline`, `resources` |
| `IncidentReplayEngine` | incident | `model` (failure model), `replay` (one strategy), `compare` (recorded + others + fidelity); `Report.format()` |
| `IncidentCli` | cli | `events`, `incidents`, `incident show`, `incident replay`: offline commands and shell printing |

### Changed existing classes (and why)

| Class | Change | Why |
|---|---|---|
| `OrchestrationService` | creates log + publisher + recorder + bridge; publishes workload events in deploy/stop/start/restart/scale/set-strategy/remove/restore, and a chaos event before `chaos-crash`; `restore` recovers the log first; + `events()`, `incidents()`, `now()`, `subscribe()`; `close` closes the log | real-mode events; restore refuses a damaged log |
| `Simulation` | publisher + in-memory store + bridge; workload events in `deploy`/`stop`; + `publish`, `setExperiment`, `events`, `subscribe` | simulated events, same classes as real mode |
| `SimulatedRunner` | + `defineInstance(id, behaviour)` | replay gives the fault only to the instances that failed |
| `FailureModel` | + `Replayed(firstFailureAt, uptime, faultEnd)` | the uptime model of a replayed incident |
| `ChaosInjector` | each recorded injection is also published as an event | chaos is an event source |
| `MetricsCollector` | `downtime(...)` is now `public` | incidents use exactly the same downtime sweep |
| `SimulationCli` | `--save-events FILE`, experiment id on chaos runs, end marker, events off only for very large runs that save nothing | offline incident commands on simulated runs; memory of 10k-instance runs |
| `Command`, `CommandParser`, `CLIApplication` | + `events [name] [--last N]`, `incidents`, `incident show <id>`, `incident replay <id> [--compare S]... [--duration D]` | shell commands |
| `ContainerCraft` | + offline `events`, `incidents`, `incident show/replay` | one-shot commands that only read files (decision 1) |

### Important methods explained
- **`EventLog.append`**: recover once if not done yet. Build the line (seq = last + 1, CRC of the
  event JSON), write it in one buffer, force to disk if `sync`, then raise the last sequence number.
- **`EventLog.scan`**: walks the bytes line by line. Each line must match the format and its CRC,
  and have the expected seq. A problem on the last line marks a repairable tail; earlier, it is
  `CorruptEventLogException`.
- **`LifecycleEventBridge.onStateChanged`**: finds the last published change in the instance's
  history (by identity) and publishes everything after it.
- **`IncidentManager.incidents`**: one pass over the events. Per workload it tracks up periods,
  launch times (for the startup estimate), the open incident and the moment all of its instances
  were up. Before each event of a workload it checks whether the open incident has become stable.
- **`IncidentReplayEngine.compare`**: builds the model once. It replays the recorded strategy first,
  then each alternative, each in a fresh simulation on the same model. It computes the replay's own
  incidents from the replay's own events, then runs the fidelity check.

## D/E. Code and file locations

```
src/main/java/com/containercraft/
  events/EventType.java, DomainEvent.java, EventListener.java, EventPublisher.java      NEW
  events/EventLog.java, CorruptEventLogException.java, EventRecorder.java              NEW
  events/InMemoryEventStore.java, LifecycleEventBridge.java, StateProjection.java       NEW
  model/Incident.java                                                                  NEW
  incident/IncidentManager.java, IncidentReplayEngine.java                             NEW
  cli/IncidentCli.java                                                                 NEW
  control/OrchestrationService.java, simulation/Simulation.java, SimulatedRunner.java,
  simulation/FailureModel.java, chaos/ChaosInjector.java, evaluation/MetricsCollector.java,
  cli/Command.java, CommandParser.java, CLIApplication.java, SimulationCli.java,
  ContainerCraft.java                                                                  changed
src/test/java/com/containercraft/
  events/EventLogTest.java             NEW (8)
  events/LifecycleEventsTest.java      NEW (5)
  incident/IncidentManagerTest.java    NEW (9, hand-computed)
  incident/IncidentReplayEngineTest.java NEW (7, hand-computed)
  control/EventsRealProcessTest.java   NEW (2, real processes)
  cli/IncidentCommandsTest.java        NEW (3)
samples/phase6-demo.txt                NEW real-mode demo
.gitignore                             + cc-demo6/
<data dir>/events.jsonl                the event log (created by the shell)
```

## F. Build commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
```

## G. Test commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=EventLogTest,LifecycleEventsTest,IncidentManagerTest,IncidentReplayEngineTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=EventsRealProcessTest,IncidentCommandsTest"
Get-Content samples\phase6-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo6
java -jar target\containercraft-0.1.0-SNAPSHOT.jar incidents --data cc-demo6
java -jar target\containercraft-0.1.0-SNAPSHOT.jar events --data cc-demo6 --workload pay --last 4
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chaos --workloads 2 --instances 2 --duration 10m --startup 2s --strategy backoff --scenario repeated-failure:target=svc-1-1,times=6,every=5s,at=1m --scenario crash:target=svc-2-2,at=4m --scenario random-crash:p=0.01,every=10s,target=svc-2 --save-events sim-events.jsonl
java -jar target\containercraft-0.1.0-SNAPSHOT.jar incidents --log sim-events.jsonl
java -jar target\containercraft-0.1.0-SNAPSHOT.jar incident replay INC-001 --log sim-events.jsonl
```
(Several test classes are separated by **commas**. `docs/05-PHASE-5.md` showed them joined with `+`,
which Surefire does not accept for classes; it is corrected there.)

What the tests cover:
- **Event log:**
  - every field round-trips, including quotes and non-ASCII text;
  - line format and CRC;
  - an unfinished last line is cut off and the sequence continues;
  - a complete last line with a wrong CRC is cut off;
  - damage before the last line is refused (the file stays byte-identical, appends are refused);
  - a sequence gap is detected;
  - a newer schema version is refused;
  - 4 threads × 200 appends give 800 gapless unique sequence numbers.
- **Events:**
  - transition-to-type mapping;
  - out-of-order and repeated notifications give each change exactly once, in true order, with the
    exit code extracted;
  - a failing listener does not stop the others;
  - a simulation with a crash loop: the state rebuilt from events equals the live instances (state,
    runs, restarts);
  - the same simulation gives identical events.
- **Incidents (hand-computed):**
  - single crash: recovery 3 s, downtime 3 s, startup estimate 2 s;
  - OPEN until 30 s stable;
  - a failure within the window joins the incident, a later one starts INC-002 (downtime 7 s with 2
    desired);
  - give-up gives an OPEN CRASH_LOOP incident with downtime 499 s;
  - a stop from CRASH_LOOP abandons it;
  - a stop after recovery counts as resolved;
  - health check then kill counts as one failure (downtime 8 s);
  - cause categories, id order, timeline.
- **Replay (hand-computed):**
  - uptime-model extraction: first failure 12 s, uptime 4 s, fault end 51 s;
  - the recorded strategy reproduces failures, restarts, downtime and recovery exactly;
  - `always:delay=1s` against the same conditions: 7 failures, recovery 45 s, every restart exactly
    1 s after its failure (its own decisions);
  - backoff with 2 attempts gives up;
  - chaos kills are replayed as external kills and reproduce the recording;
  - a fault that never ended persists, and downtime is equal over the same window (232 s);
  - instance-id mapping;
  - an unknown strategy is rejected.
- **Real processes:**
  - a Java child exits with code 3 under backoff (2 attempts): 3 crashes, then CRASH_LOOP;
  - every lifecycle event continues where the previous one of that instance ended;
  - the projection equals the live view;
  - 1 incident, CRASH_LOOP, ABANDONED after `stop`;
  - after a restart of ContainerCraft with half a line appended, the tail is repaired (restore
    warning), seq continues without gaps, and `WORKLOAD_RESTORED` and the earlier shutdown stops are
    in the log.

  Passed 3 extra repeat runs.
- **CLI:** parsing and errors; offline `incidents`/`incident show`/`incident replay`/`events` on a
  saved simulation; missing log; unknown id; `--save-events` never overwrites; not with `--compare`.

## H. Expected output

All output below was produced on Windows on 2026-12-09 by the commands in G (copied, not edited;
cut where marked).

### Test run (`clean package`)
```
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.cli.IncidentCommandsTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.control.EventsRealProcessTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.events.EventLogTest
[containercraft] event listener failed: java.lang.IllegalStateException: boom
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.events.LifecycleEventsTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.incident.IncidentManagerTest
[INFO] Tests run: 7, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.incident.IncidentReplayEngineTest
[INFO] Tests run: 243, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
243 = 209 from Phases 1–5 + 34 new. The `boom` line is expected: it comes from the test that checks
that one failing listener does not stop the others.

### Real-mode demo (`samples/phase6-demo.txt`, cut)
`pay` runs `flaky.py`, which exits with code 3 about 2 s after every start; backoff (3 attempts)
gives up. `web` is a ticker that gets one confirmed chaos crash.
```
cc> incidents
ID       WORKLOAD     STATUS    KIND             CAUSE                START                    FAILS RESTARTS LOOPS  DOWNTIME  RECOVERY  STRATEGY
INC-001  pay          OPEN      CRASH_LOOP       crash (exit code 3)  2026-12-09T16:19:03.992Z     4        3     1     29.3s         -  backoff:initial=1s,max=8s,attempts=3
INC-002  web          RESOLVED  SINGLE_FAILURE   chaos                2026-12-09T16:19:05.037Z     1        1     0      1.0s      1.0s  always:delay=1s
cc> incident show INC-001
incident INC-001  pay  OPEN  CRASH_LOOP
  cause:          crash (exit code 3)  (exit code 3 after 2458ms)
  started:        2026-12-09T16:19:03.992Z
  ended:          - (open; observed until 2026-12-09T16:19:40.234Z)
  strategy:       backoff:initial=1s,max=8s,attempts=3
  failures:       4, restart attempts 3, crash-loop entries 1
  downtime:       29.3s
  startup (est.): 29ms
  failures (time since start, how long the run had been up):
    +0ms       pay-1        up 2.4s
    +3.4s      pay-1        up 2.3s
    +7.8s      pay-1        up 2.3s
    +14.1s     pay-1        up 2.3s
  timeline:
    +0ms  PROCESS_CRASHED  pay-1 -> FAILED  (exit code 3 after 2458ms)
    +43ms  RESTART_REQUESTED  pay-1 -> BACKOFF  (backoff attempt 1/3, delay 1s)
    +1.1s  RESTART_STARTED  pay-1 -> RESTARTING  (restart by backoff)
    ...
    +14.1s  CRASH_LOOP_ENTERED  pay-1 -> CRASH_LOOP  (gave up after 3 restarts without a stable run; ...)
cc> events web --last 8
    4  2026-12-09T16:19:01.835Z  WORKLOAD_CREATED    web           (deploy)
    ...
    9  2026-12-09T16:19:04.958Z  CHAOS_INJECTED      web-1         process crash requested by user (pid 20084)
   10  2026-12-09T16:19:05.037Z  PROCESS_CRASHED     web-1        RUNNING -> FAILED  (chaos: process crash requested by user, exit code 1 after 3196ms)
   11  2026-12-09T16:19:05.039Z  RESTART_REQUESTED   web-1        FAILED -> BACKOFF  (always restart (exit code 1))
   14  2026-12-09T16:19:06.039Z  RESTART_STARTED     web-1        BACKOFF -> RESTARTING  (restart by always)
   15  2026-12-09T16:19:06.065Z  RESTART_COMPLETED   web-1        RESTARTING -> RUNNING  (restarted pid=19364)
cc> incident replay INC-001 --compare always:delay=1s --compare circuit-breaker:threshold=3,window=60s,cooldown=30s
replay of INC-001 (pay, CRASH_LOOP, crash (exit code 3), recorded strategy backoff:initial=1s,max=8s,attempts=3)
failure model: process crashes (uptime model): startup 29ms, first failure at pay-1=10.0s, uptime per run 2.3s, fault persists (the recorded incident never recovered), replay length 46.4s
(simulated replay: timings are estimates from the recorded events)

STRATEGY                                               STATUS FAILURES RESTARTS WASTED  LOOPS  DOWNTIME  RECOVERY
recorded: backoff:initial=1s,max=8s,attempts=3           OPEN        4        3      -      1     29.4s         -
backoff:initial=1s,max=8s,attempts=3 (recorded)          OPEN        4        3      3      1     29.4s         -
always:delay=1s                                          OPEN       11       11     10      0     11.3s         -
circuit-breaker:threshold=3,window=60s,cooldown=30s      OPEN        3        2      2      1     31.7s         -

replay with the recorded strategy vs. the recording:
  failures  recorded 4        replayed 4        match
  restarts  recorded 3        replayed 3        match
  status    recorded OPEN     replayed OPEN     match
  downtime  recorded 29.4s    replayed 29.4s    match
  recovery  recorded -        replayed -        match
  the replay reproduces the recording within the tolerances
cc> stop pay
cc> incidents
INC-001  pay          ABANDONED CRASH_LOOP       crash (exit code 3)  2026-12-09T16:19:03.992Z     4        3     1     29.7s         -  backoff:initial=1s,max=8s,attempts=3
INC-002  web          RESOLVED  SINGLE_FAILURE   chaos                2026-12-09T16:19:05.037Z     1        1     0      1.0s      1.0s  always:delay=1s
```
Checked by hand:
- **INC-002:** crashed at :05.037 and was ready again at :06.065, so recovery and downtime are
  1.0 s; it stayed up for more than 30 s, so it is RESOLVED.
- **INC-001:** stays OPEN in CRASH_LOOP and becomes ABANDONED with `stop pay`. Its downtime grows
  from 29.3 s to 29.7 s because the observation window grew until the stop.
- **Replay:** the recorded downtime in the replay table (29.4 s) is a little higher than in the
  first `incidents` table (29.3 s). The replay ran a moment later, so the open incident had been
  observed slightly longer.

What the replay shows for this one incident (a fault that never ended, so no strategy recovers):
- **always:** restarts 11 times in the same window. Each restart is wasted, but in total it is up
  the longest (downtime 11.3 s).
- **backoff** and **circuit-breaker:** stop trying. Weighing these trade-offs is Phase 7.

**After the session:**
- Offline `incidents --data cc-demo6` printed the same two incidents (INC-001 ABANDONED).
- `events --data cc-demo6 --workload pay --last 4` ended with `WORKLOAD_STOPPED` and
  `CRASH_LOOP -> STOPPED (manual stop)`.
- 0 Python processes were left.

**Damaged log:** after changing one byte on line 3 of a copy of `cc-demo6/events.jsonl`:
```
[containercraft] cannot load saved state: ...\cc-bad\events.jsonl: line 3 fails its CRC check; this is not an interrupted write at the end, so the log was not changed
[containercraft] fix or move the file, then start again.
```
The shell exited with code 1 and the file was byte-identical afterwards. The offline `incidents`
command gave the same message.

### Simulation: record a chaos run, list its incidents, replay one
```
[events] 44 events written to ...\ev-a.jsonl (read with: incidents --log ...\ev-a.jsonl)

ID       WORKLOAD     STATUS    KIND             CAUSE                START                    FAILS RESTARTS LOOPS  DOWNTIME  RECOVERY  STRATEGY
INC-001  svc-1        OPEN      CRASH_LOOP       chaos                2026-01-01T00:01:00Z         6        5     1     8m55s         -  backoff
INC-002  svc-2        RESOLVED  SINGLE_FAILURE   chaos                2026-01-01T00:04:00Z         1        1     0        3s        3s  backoff

replay of INC-001 (svc-1, CRASH_LOOP, chaos, recorded strategy backoff)
failure model: external kills (replayed at the recorded times, if the instance is running): startup 2s, kills at svc-1-1@12s svc-1-1@17s svc-1-1@22s svc-1-1@27s svc-1-1@37s svc-1-1@57s, replay length 9m12s

STRATEGY                                               STATUS FAILURES RESTARTS WASTED  LOOPS  DOWNTIME  RECOVERY
recorded: backoff                                        OPEN        6        5      -      1     8m55s         -
backoff (recorded)                                       OPEN        6        5      5      1     8m55s         -
always:delay=1s                                      RESOLVED        6        6      5      0       18s       48s
backoff:initial=1s,max=30s,attempts=5                    OPEN        6        5      5      1     8m55s         -
circuit-breaker:threshold=3,window=60s,cooldown=30s  RESOLVED        4        4      3      2     1m10s     1m17s

replay with the recorded strategy vs. the recording:
  failures  recorded 6        replayed 6        match
  ...
  the replay reproduces the recording within the tolerances
```
(`backoff` and `backoff:initial=1s,max=30s,attempts=5` are the same strategy written two ways: the
defaults.)

What this shows:
- **Kill times:** the kill times 12, 17, 22, 27, 37, 57 s are the recorded ones. The injector killed
  only when the instance was running, so the gaps are where the instance was waiting in backoff.
- **always:** was running at all 6 recorded kill times and still recovered after 48 s.
- **circuit-breaker:** paused in CRASH_LOOP after 3 failures and missed two of the kills
  (4 failures).
- **Determinism:** two complete runs (record, list, replay) were compared with `cmp`. The event
  files, incident lists and replay reports were byte-identical. The `chaos` console output differed
  only in the printed file name.

**Large runs still work:** `simulate --workloads 2000 --instances 5 --nodes 400 ...` (10,000
instances, 10 min virtual) took about 11 s of real time. Events are not kept there, because nothing
is saved.

## I. Common errors and debugging

| Symptom | Cause / fix |
|---|---|
| `cannot load saved state: ... line N fails its CRC check; ... not changed` | The log was damaged before its last line (edited by hand, disk error). It is never repaired silently. Move it away (history is lost) or restore it from a backup. |
| Restore warning `event log: cut off a damaged last line` | Normal after a crash or power cut during a write; the unfinished event is dropped. |
| `no event log at cc-data\events.jsonl` | Offline commands default to `cc-data`; give `--data <dir>` (the shell's data directory) or `--log <file>`. |
| `incident replay` says `1 of 5 checks differ` | The failure model is a simplification (see B). Read the model line; e.g. very irregular uptimes make the median uptime less accurate. |
| An incident stays OPEN after the service came back | It must stay up for 30 s. Offline, "now" is the last event in the log. |
| `--save-events ... already exists` | Logs are never overwritten; choose a new file name. |
| `-Dtest=A+B` runs nothing | Separate test classes with commas: `-Dtest=A,B`. |
| A stop of a crash-looping instance did not end its incident (bug found while writing the tests) | From BACKOFF/CRASH_LOOP/FAILED an instance goes straight to STOPPED, without STOPPING; the incident rules now treat both as a stop. |
| `could not write event RESTART_STARTED ... : null`, then the same for PROCESS_STOPPING/STOPPED (bug found 2026-12-14 in the build output) | Shutdown interrupts the control thread (`shutdownNow`); a `FileChannel` closes itself when its writing thread is interrupted (`ClosedByInterruptException`) and then refused every later write, so the shutdown events were lost. Fixed in `EventLog.append`: the interrupt flag is cleared for the write and restored; if one still arrives, the file is reopened, a half-written line is cut off and the event is written again. After `close()` appends throw `EventLog.ClosedException` (the recorder notes it once) instead of silently reopening the file. Tests: `EventLogTest.anInterruptedWriter...`, `aClosedLogRefuses...`. |

## J. Completion checklist
- [x] Events with id, type, workload, timestamp, data, experiment id (incident ids belong to the
      computed incidents, which list their event ids)
- [x] EventPublisher / EventListener / EventRecorder; one global order
- [x] Append-only JSON Lines log with seq + CRC32; versioned; interrupted last write repaired;
      other damage refused; fsync in real mode
- [x] State reconstructable from the log (`StateProjection`, checked against live instances in
      simulation and real mode)
- [x] IncidentManager with all spec fields; single failure, repeated failure and crash loop distinguishable
- [x] IncidentReplayEngine: load incident, extract failure conditions, recreate workload, reproduce
      timing, run the original strategy, run alternatives, collect results, comparison report
- [x] Replay never reuses old restart decisions (tested: each strategy's own restart times)
- [x] Replay with the original strategy compared to the recording with tolerances
- [x] Shell `events`, `incidents`, `incident show`, `incident replay`; offline one-shot versions;
      `--save-events` for simulations
- [x] 34 new tests; full build 243/243 on Windows; real-process demo; repeatability checked
- [x] Status updated in CLAUDE.md and README.md

### Known limitations
- The log is never rotated or compacted. One event is about 300 bytes, so one change per second is
  about 26 MB a day.
- Incidents and `events` read the whole log on each request; fine at the sizes of this project.
- Phase 5 metrics are still kept in memory, not recomputed from the log.
- Replay simplifications:
  - health-check failures are replayed as crashes;
  - one median uptime for all runs;
  - external kills are replayed only at the recorded kill times. Chaos ticks that found the instance
    not running were never recorded as failures, so they are not replayed;
  - a fault that never ended is assumed to last the whole replay;
  - instances beyond the desired count are dropped;
  - placement on nodes is not replayed.
- Event order of a chaos kill: in real mode `CHAOS_INJECTED` comes before the `PROCESS_CRASHED` it
  causes. In the simulation it comes right after, at the same virtual time, because the injector
  records whether the kill hit.

### Thread-safety and OS notes
- **Global order:** `EventPublisher.publish` is synchronized, so events from the CLI thread, the
  control thread and process-exit threads reach the log in one order; `seq` is that order. The
  `EventLog` methods are synchronized too.
- **Lock order:** bridge → instance (reading its history, then released) → publisher → log.
  Workload events are published while a user action holds `Workload.lock()`. No event listener takes
  a workload or instance lock, so there is no cycle. The ProcessManager still notifies listeners
  outside instance locks (Phase 2 rule).
- **Windows:** the log is written with `\n` only. The reader also accepts `\r\n` (for a file saved by
  a Windows editor). Every append is forced to disk, which costs a few milliseconds per event; that
  is fine at supervision rates.
- **Failed writes:** a failed write (e.g. a full disk) is reported on stderr and counted; supervision
  goes on.
