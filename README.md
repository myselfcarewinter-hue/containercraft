# ContainerCraft: ResilienceLab

A Java 21 self-healing process orchestrator with chaos testing, incident replay and recovery-policy
evaluation. Academic prototype — a **process supervisor, not a container runtime**.

## Quick start
```bash
mvn clean package
java -jar target/containercraft-0.1.0-SNAPSHOT.jar shell
cc> deploy flaky -- python3 samples/flaky.py
cc> status flaky
cc> exit
```
(On Windows use `python` instead of `python3`.)

### Windows without Maven installed
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 package
java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell
Get-Content samples\phase2-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo
Get-Content samples\phase3-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo3
java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name flaky-py -- python samples\flaky.py
java -jar target\containercraft-0.1.0-SNAPSHOT.jar simulate --strategy always --failure crash-loop:after=3s,until=2m
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare-schedulers
```
Phase 5 adds chaos experiments and metrics:
```powershell
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chaos --scenario crash:target=svc-1-1,at=30s --scenario random-crash:p=0.02,every=5s --compare always --compare backoff
Get-Content samples\phase5-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo5
```
In the shell: `metrics [name]`, and `chaos-crash <instance-id> --confirm` (ends one instance that
ContainerCraft launched; nothing happens without `--confirm`).

Phase 6 records every change in an append-only event log (`<data>/events.jsonl`) and groups
failures into incidents, which can be replayed in the simulation under other restart strategies:
```powershell
Get-Content samples\phase6-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo6
java -jar target\containercraft-0.1.0-SNAPSHOT.jar incidents --data cc-demo6
java -jar target\containercraft-0.1.0-SNAPSHOT.jar incident replay INC-001 --data cc-demo6 --compare always:delay=1s
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chaos --scenario repeated-failure:target=svc-1-1,times=6,every=5s,at=1m --save-events sim.jsonl
```
In the shell: `events [name] [--last N]`, `incidents`, `incident show <id>`, `incident replay <id>`.

Phase 7 compares strategies under identical conditions, writes reports (JSON + CSV) and recommends
a strategy; nothing changes until you approve it in the shell:
```powershell
Get-Content samples\phase7-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo7
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare --scenario repeated-failure:target=svc-1-1,times=8,every=5s,at=1m --runs 5
java -jar target\containercraft-0.1.0-SNAPSHOT.jar recommend --report reports\compare-chaos-seed42-5runs.json
java -jar target\containercraft-0.1.0-SNAPSHOT.jar report
```
In the shell: `recommend <name> [--weights balanced|lowest-downtime|fewest-restarts|highest-success]`,
then `approve` or `reject`.

Phase 8 runs the controlled experiments and draws the graphs (everything simulated, fixed seeds):
```powershell
powershell -ExecutionPolicy Bypass -File .\experiments\run-experiments.ps1
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chart experiments\results\E1-transient-crash-loop.json
```
Results, reports and charts: `experiments/results/` (see [docs/FINAL-REPORT.md](docs/FINAL-REPORT.md) section 5).

`simulate`, `compare-schedulers` and `chaos` are offline: they run virtual workloads on a virtual clock
(no real processes) and are repeatable for the same `--seed`.
Shell commands: `deploy`, `list`, `status`, `stop`, `start`, `restart`, `scale`, `remove`, `logs`,
`set-strategy`, `reconcile`, `sleep`, `help`, `exit`. Restart strategies: `always`, `on-failure`,
`backoff`, `circuit-breaker`; health checks: `alive`, `tcp:PORT`. Saved state lives in `cc-data/` (`--data DIR` to change).

## Documentation
- **[docs/FINAL-REPORT.md](docs/FINAL-REPORT.md) — final report: deliverables, OOP and design patterns, experiments with graphs, testing, limitations**
- **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — architecture diagram, UML class diagrams, lifecycle state diagram, sequence diagrams, threads**
- [docs/00-SPEC-REVIEW.md](docs/00-SPEC-REVIEW.md) — contradictions, risks, decisions
- [docs/01-PHASE-1.md](docs/01-PHASE-1.md) — Phase 1 design, code guide, tests, debugging
- [docs/02-PHASE-2.md](docs/02-PHASE-2.md) — Phase 2 lifecycle, registry, persistence, shell
- [docs/03-PHASE-3.md](docs/03-PHASE-3.md) — Phase 3 restart strategies, recovery, health checks, reconciliation
- [docs/04-PHASE-4.md](docs/04-PHASE-4.md) — Phase 4 discrete-event simulation, simulated runner, nodes, schedulers
- [docs/05-PHASE-5.md](docs/05-PHASE-5.md) — Phase 5 chaos injection (6 scenarios) and metrics (downtime, MTTR, wasted restarts)
- [docs/06-PHASE-6.md](docs/06-PHASE-6.md) — Phase 6 append-only event log, incidents, incident replay under other strategies
- [docs/07-PHASE-7.md](docs/07-PHASE-7.md) — Phase 7 policy evaluation, CSV/JSON reports, recommendation with user approval
- [docs/08-PHASE-8.md](docs/08-PHASE-8.md) — Phase 8 experiments, SVG charts, diagrams, final documentation
- [docs/09-GUI.md](docs/09-GUI.md) — the desktop app: architecture, screens, tests, installer

## Progress

| Phase | Week | Scope | Status |
|---|---|---|---|
| 1 | 1 | Maven setup, `WorkloadRunner`, real process execution, logs, PID identity | **Done** — 32/32 tests pass on Windows |
| 2 | 2 | Lifecycle state machine, process registry, persistence, interactive CLI shell | **Done** — 105/105 tests pass on Windows |
| 3 | 3 | Restart strategies, RecoveryManager, health checks, reconciliation engine | **Done** — 144/144 tests pass on Windows |
| 4 | 4 | Virtual clock, SimulatedRunner, simulated nodes, schedulers | **Done** — 182/182 tests pass on Windows |
| 5 | 5 | Chaos injector, metrics collection | **Done** — 209/209 tests pass on Windows |
| 6 | 6 | Event log (event sourcing), incidents, replay engine | **Done** — 243/243 tests pass on Windows |
| 7 | 7 | Policy evaluator, reports, recommendation engine, integration tests | **Done** — 266/266 tests pass on Windows |
| 8 | 8 | Bug fixing, docs, diagrams, experiments; JavaFX dashboard (optional) | **Done** — 272/272 tests pass on Windows; experiments + 26 charts; dashboard built afterwards as the desktop app (see below) |

### Desktop app (`containercraft gui [--data DIR]`, JavaFX 21 + AtlantaFX, spec Module N)

| Step | Scope | Status |
|---|---|---|
| 1 | App frame, supervisor connection, background jobs, themes, Settings, one-supervisor-per-folder lock | **Done** — 274 tests pass |
| 2 | Dashboard (live tiles, chart, events) and Workloads (control, logs, deploy dialog) | **Done** — 282 tests pass |
| — | Restyle: lavender/black themes, Lucide icons, Plus Jakarta Sans, neon + silk headlines, responsive layout | **Done** — 285 tests pass |
| 3 | Incidents (list, time strip, timeline, simulated replay) and Policy comparison (charts, approve/reject) | **Done** — 291 tests pass; not yet clicked by hand |
| 4 | Chaos Lab (simulated experiments, strategy comparison, confirmed real crash), Nodes (simulated estimates, scheduler comparison), Reports (list, charts, SVG export) | **Done** — 298 tests pass; not yet clicked by hand |
| 5 | Polish (app icon, installed-app folders), [docs/09-GUI.md](docs/09-GUI.md), installer script | **Done** — 303 tests pass; `dist\ContainerCraft-0.1.0.msi` installed on Windows and hand-tested (deploy, restarts, logs, stop, incidents, replay) |
| — | Full hand test of every page (2026-12-15); 17 fixes (see docs/09-GUI.md), incl. tile trend values on hover/touch and time stopped by hand no longer counted as downtime | **Done** — 309 tests pass; `dist\ContainerCraft-0.1.2.msi` installed and checked by hand |

Optional: daemon mode, log rotation.

## Limitations (honest list, kept up to date)
- No isolation, no CPU/memory enforcement on real processes.
- Real CPU %/memory are not measured; simulated resource values are model estimates.
- Windows: `destroy()` is forceful, so there is no graceful stop.
- Health checks are `alive` and `tcp:PORT` only (TCP connect, no HTTP request).
- Restart-strategy memory (attempt counters, circuit state) lives in memory: it starts fresh after
  ContainerCraft restarts.
- Simulation: estimated usage equals the resource request; a simulated stop is instant; node
  failure is not modelled yet; the simulation is offline, not part of the shell.
- Recommendations are a weighted score of measured (simulated) metrics, not machine learning; their
  evidence is only as good as the scenario or the replay's failure model.
- Replay uses a failure model extracted from the recorded timings (external kills at the recorded
  times, or a median uptime for process crashes); it is a simulation, not a re-execution. The event
  log is never rotated.
- Metrics live in memory: shell metrics cover the current session only. Downtime counts any time
  with fewer ready instances than desired (degraded counts); time stopped by hand does not count.
  Real-process chaos is only `chaos-crash`.
- Supervision lasts as long as the shell is open; `exit` stops the processes (workloads are
  restored next time); the desktop app supervises while it is open. No daemon mode (optional in the spec).
- Built and tested on Windows only; Linux/macOS are untested. Not checked by hand: interactive
  keyboard use and Ctrl+C in the shell.
