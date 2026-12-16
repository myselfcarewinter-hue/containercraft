# CLAUDE.md — ContainerCraft: ResilienceLab

This file is read automatically by Claude Code at the start of every session. Keep it up to date.

## What this project is
A Java 21 **process supervisor** (not a container runtime) for an 8-week academic OOP project.
It launches real OS processes, detects crashes, restarts them using interchangeable restart
strategies, records failures as immutable events, replays incidents in a deterministic simulator
under different strategies, compares them with metrics, and recommends a strategy (user approves).

- Full specification: `docs/SPEC.md` (the source of truth for requirements)
- Decisions and risks: `docs/00-SPEC-REVIEW.md`
- Per-phase write-ups: `docs/01-PHASE-1.md`, then `docs/02-PHASE-2.md`, ...

## Current status
- Phase 1 (runner abstraction, real process execution, logs, PID identity): **done and verified
  on Windows** (2026-12-08). Fixed a Windows CRLF bug in `LogTail` (see docs/01-PHASE-1.md).
- Phase 2 (lifecycle state machine, registry, file persistence, interactive shell): **done and
  verified on Windows** (2026-12-09): `mvn-local.ps1 clean package` -> 105 tests, 0 failures;
  demos (script, restore, orphan cleanup, corrupt file) OK. See docs/02-PHASE-2.md.
  Not yet checked by hand: interactive keyboard use, Ctrl+C in the shell on Windows.
- Decision A1 implemented as recommended (interactive shell); the student asked to proceed with Phase 2.
- Early untested drafts (`drafts/phase2-plus/`) existed until Phase 8; every phase was written
  fresh instead, and the folder was removed on 2026-12-10.
- Phase 3 (restart strategies, RecoveryManager, health checks, ReconciliationEngine, control
  thread): **done and verified on Windows** (2026-12-09): `mvn-local.ps1 clean package` -> 144 tests,
  0 failures; `samples/phase3-demo.txt` demo + restore OK. See docs/03-PHASE-3.md.
  Phase 3 was written fresh too, not from the early drafts.
- Phase 4 (VirtualClock, SimulationEngine, SimulatedRunner, FailureModel, WorkerNode, Cluster,
  3 schedulers, SchedulerComparison, `simulate` / `compare-schedulers` commands): **done and verified
  on Windows** (2026-12-09): `mvn-local.ps1 clean package` -> 182 tests, 0 failures; jar commands
  OK; same seed -> identical output across JVMs. See docs/04-PHASE-4.md. The simulation reuses the
  real ProcessManager/RecoveryManager/ReconciliationEngine unchanged via the three seams
  (WorkloadRunner, TimeProvider, TaskScheduler). Drafts' simulation parts are superseded.
- Phase 5 (MetricsCollector + WorkloadMetrics/NodeMetrics in `evaluation`; ChaosInjector with the 6
  scenarios, FailureScenario text forms, ChaosExperiment in `chaos`; `chaos` offline command with
  `--compare`; shell `metrics` and `chaos-crash <id> --confirm`): **done and verified on Windows**
  (2026-12-09): `mvn-local.ps1 clean package` -> 209 tests, 0 failures; `samples/phase5-demo.txt`
  (real processes) + chaos experiments OK and repeatable. See docs/05-PHASE-5.md (metric definitions
  are final there: degraded = downtime, stability window 30 s, recovery window 5 min).
- Phase 6 (events package: DomainEvent/EventType, EventPublisher, EventLog = append-only JSON Lines
  with seq + CRC32 + schema version, EventRecorder, LifecycleEventBridge, StateProjection;
  model/Incident; incident/IncidentManager + IncidentReplayEngine; shell + offline `events`,
  `incidents`, `incident show|replay`; `--save-events` for simulate/chaos): **done and verified on
  Windows** (2026-12-09): `mvn-local.ps1 clean package` -> 243 tests, 0 failures;
  `samples/phase6-demo.txt` (real processes) OK; replay with the recorded strategy reproduces
  recordings; same seed -> byte-identical logs/incidents/replays. See docs/06-PHASE-6.md.
- Phase 7 (evaluation: EvaluationScenario + ChaosScenario/IncidentScenario, PolicyEvaluator, RunMetrics,
  StrategyResult, ComparisonReport JSON/CSV, SchedulingReport, Weights, RecommendationEngine;
  simulation/SimulationSetup; shell `recommend`/`approve`/`reject`; offline `compare`, `recommend`,
  `report`; `compare-schedulers --report-dir`): **done and verified on Windows** (2026-12-10):
  `mvn-local.ps1 clean package` -> 266 tests, 0 failures; `samples/phase7-demo.txt` (real processes:
  crash loop -> recommend -> approve -> persisted) OK; 10-run experiment repeatable byte for byte.
  See docs/07-PHASE-7.md.
- Phase 8 (SvgChart + `chart` command; `compare-schedulers --runs`; SchedulingReport per seed;
  `experiments/run-experiments.ps1` -> `experiments/results/` with 26 SVG charts; docs/ARCHITECTURE.md
  (Mermaid, all 7 diagrams rendered and checked against code); docs/FINAL-REPORT.md): **done and
  verified on Windows** (2026-12-10): `mvn-local.ps1 clean package` -> 272 tests, 0 failures;
  experiments rerun gave identical results (except measured latency). See docs/08-PHASE-8.md.
- Desktop app (spec Module N, requested after Phase 8; JavaFX 21 + AtlantaFX Primer themes + Ikonli
  Feather icons; dark default; `.msi` installer wanted at the end, needs WiX installed by the student).
  Plan: step 1 foundation, 2 Dashboard + Workloads, 3 Incidents + Policy, 4 Chaos + Nodes + Reports,
  5 polish + docs/09-GUI.md + installer. **Step 1 done** (2026-12-10): `ui` package (ContainerCraftApp,
  GuiLauncher, MainWindow, SupervisorConnection, BackgroundJobs, ThemeManager, Toasts, Dialogs, Page,
  Snapshots, components, pages/Settings + placeholders), `containercraft gui [--data DIR]`,
  DataDirectoryLock (one supervisor per data folder, shell or app); 274 tests pass.
  **Step 2 done** (2026-12-10): Dashboard (dotted-waves header, 4 stat tiles with trend lines, instances
  chart with hover, workloads at a glance, needs-attention with actions, live event timeline) and
  Workloads (filterable list, start/stop/restart/scale/strategy/remove with confirmations, instances,
  live log tail, per-workload events, configuration; Deploy dialog with per-field validation and
  examples; Ctrl+N). New: LiveData (polls the service every 2 s off the FX thread), WorkloadActions,
  ui/model view-models (FleetSummary, History, DeployForm, WorkloadStatus, EventText) + ViewModelTest;
  Settings "Reduce motion". The student chose to keep JavaFX and imitate the shadcn/React Bits looks
  (Dotted Waves, analytics tiles, tool-call timeline) rather than switch to React. 282 tests pass.
  Screenshots: docs/screenshots/gui-step2/. Not yet clicked by hand (computer-use cannot attach).
  Icons switched from Ikonli Feather to **Lucide** (student's request, lucide.dev): SVGs copied unchanged
  from github.com/lucide-icons/lucide into `ui/icons/` (+ LUCIDE-LICENSE.txt, ISC), drawn by
  `components/LucideIcon` as SVGPath strokes; Ikonli removed from the pom. 284 tests pass.
  **Lavender restyle** (2026-12-12, student's reference image: soft violet/lavender/pink, white cards,
  "use little color"): design tokens in app.css (`.theme-light` / `.theme-dark` redefine the AtlantaFX
  `-color-*` variables + `-cc-*` app tokens; ThemeManager.track puts the class on the scene root,
  Dialogs.styleLike on dialogs); gradient page background, glass sidebar/status bar, borderless white
  cards with soft shadows, pastel tile icons, progress bars in Dashboard workload rows, page fade-in
  (off with Reduce motion). Responsive: compact icon sidebar < 1180 px, top bar shortens < 980 px,
  `components/ResponsiveColumns` (tiles 4 -> 2 -> 1, Dashboard columns stack < 860 px), Workloads
  list above detail < 900 px; window minimum 780 x 600. 285 tests pass. Screenshots:
  docs/screenshots/gui-lavender/ (snapshots also render `narrow-light-*` at 860 px).
  **Type + headline effects** (2026-12-12, student's request): bold text uses the bundled **Plus Jakarta
  Sans** (Bold + ExtraBold .ttf from github.com/tokotype/PlusJakartaSans, OFL licence in `ui/fonts/`,
  loaded by `ui/Fonts`; downloaded with the student's OK). Sidebar name "Container Craft" =
  `components/SignalType` (neon flicker-on, occasional blink); Dashboard hero headline "Container Craft"
  = `components/MeshLettering` (silk ripple drawn in 2 px strips with sheen/shadow, billows under the
  mouse, stronger on click); both still with "Reduce motion". Dark theme is now black with light text
  (light neon letters and light silk). 285 tests pass. "ResilienceLab" tag removed from the sidebar;
  the Dashboard greets the student by name ("Good evening, Katir"; Settings > Your name, default Katir).
  **Step 3 done** (2026-12-12): `pages/IncidentsPage` (incidents recomputed from the whole event log in
  the background, throttled reload after new events; filter by workload/status; detail with numbers,
  `components/IncidentStrip` time strip, oldest-first `EventTimeline`, Replay tab = IncidentReplayEngine
  .compare in the background, shown as chip rows + downtime `components/HBarChart` + fidelity check;
  "Compare strategies for X" opens Policy) and `pages/PolicyPage` (workload/incident/goal/strategies ->
  `service.recommend` in the background; pending recommendation card with Approve (confirmed) / Reject
  via the service; "Why" sentences; 4 bar charts). View-models: IncidentView, ReplayRows, PolicyCharts,
  PolicyForm + Step3ModelTest. 291 tests pass. `-Dcc.snapshots.demo=true` runs a replay and a comparison
  before rendering (writes a report + RECOMMENDATION_MADE into the demo folder); Incidents snapshots also
  save `*-replay.png`. Screenshots: docs/screenshots/gui-step3/. Not yet clicked by hand.
  **Step 4 done** (2026-12-13): `pages/ChaosLabPage` (simulated test bed + scenario builder with the six
  types, live check via FailureScenario.parse; "Run experiment" = `model/SimRuns.chaos` in 20 virtual-time
  steps with progress + Cancel; "Compare strategies" = PolicyEvaluator + ChaosScenario, report saved to
  <data>/reports and shown with ReportView; separate "Real processes" card = service.chaosCrash after a
  confirmation), `pages/NodesPage` (real "local" node = declared sizes, not measured; simulated cluster
  via SimRuns.cluster -> `components/NodeCard` meters; scheduler comparison via SimRuns.schedulers, "Save
  as report"), `pages/ReportsPage` (ReportModel.list of <data>/reports newest first + "Open a report
  file..."; strategy reports with goal-picked recommendation, charts, metrics table; scheduler reports;
  "Export SVG charts" calls ChartCli). Shared: `pages/ReportView`, `pages/Metric`, `pages/FormGrid`
  (FormGrid.text: read editable ComboBoxes as typed text OR value - the editor is empty until shown).
  View-models: ChaosForm, SimRuns, ReportModel + Step4ModelTest. 298 tests pass. Screenshots:
  docs/screenshots/gui-step4/. Not yet clicked by hand; Chaos Lab "Compare strategies" not rendered.
  **Step 5 done except the .msi** (2026-12-13): app icon (packaging/MakeIcon.java renders the Lucide shield
  on the violet tile with JavaFX -> ui/appicon/*.png for the window, packaging/make-icon.py -> containercraft.ico);
  `ui/AppPaths` (installed app = system property jpackage.app-path: data in %USERPROFILE%\ContainerCraft\data,
  samples in <install>\app\samples; from the project: cc-data and ./samples) + AppPathsTest; Deploy examples run
  in the samples folder; on-screen name "Container Craft" everywhere (window title, texts; class names unchanged);
  PlaceholderPage removed; docs/09-GUI.md (A-J). `packaging/build-installer.ps1` (jpackage; modules from jdeps;
  output in dist\, outside target so mvn clean never hits a locked exe): `-Type app-image` built and started
  (dist\ContainerCraft\ContainerCraft.exe, ~88 MB, snapshot mode 28 PNGs, exit 0). 300 tests pass.
  **.msi built** (2026-12-13, student agreed): winget's WiX needs admin + .NET 3.5, so the official
  wix314-binaries.zip was unpacked into %USERPROFILE%\.wix\wix314 (the script adds it to PATH for its run).
  dist\ContainerCraft-0.1.0.msi (38.1 MB): per-user install to %LOCALAPPDATA%\ContainerCraft, Start menu +
  desktop shortcut; checked by its tables and an administrative extract whose exe started (28 PNGs). Not yet
  installed through its setup UI or clicked by hand.
  **Event-log fix** (2026-12-14): build output showed "could not write event ...: null" at shutdown = the
  control thread's interrupt closed the FileChannel; fixed in EventLog (see Phase 6 convention), 2 new tests,
  302 tests pass, the two affected tests ran clean 5 times; the .msi was rebuilt with the fixed jar.
  **Installed + hand-tested** (2026-12-14): the .msi installs per-user without admin (157 files, shortcuts,
  Settings > Apps), uninstall keeps user data. Computer-use CAN control the installed ContainerCraft.exe (not
  java.exe; use the keyboard for JavaFX pop-up menus; Alt+F4 needs the systemKeyCombos grant). Clicked: deploy
  example, live restarts, logs, confirmed stop, incident + replay. Fixed: installed app now keeps its own last-folder
  preference (`AppPaths.lastDirKey`, it had opened the project's cc-gui-demo) and the Logs toolbar no longer squeezes
  its controls. 303 tests pass; final .msi SHA-256 D36A0DAC...B31A. Not clicked yet: Chaos Lab, Nodes, Reports, Policy.
  **Full hand test** (2026-12-15, every page of the installed app): 17 fixes (list in docs/09-GUI.md), among them
  a stopped workload adding Dashboard downtime, replay ignoring a manual Start (Incident.manualStarts + Simulation.start),
  incidents/downtime after a killed supervisor (WORKLOAD_RESTORED closes stale up periods), strategy charts marking
  the best value per chart, window taller than the screen. Tile trend lines show time + value on hover/click/touch.
  Student's decision: time stopped by hand is no longer metrics downtime (MetricsCollector pauses observation while
  every instance is stopped; docs/05-PHASE-5.md). Tile row no longer jumps (hero keeps 2 lines; trend at tile bottom;
  hover anywhere on a tile). 309 tests pass. **0.1.2 installed** (SHA-256 FFD13031...0F22) and checked by hand: tile
  values, steady layout, stop/start keeps availability, × closes cleanly. Installer: raise `$version` in
  build-installer.ps1 for every .msi that replaces an installed one (same version = msiexec 1638).
- All 8 phases done, and the optional JavaFX desktop app (installer included). Open (optional or needs a person): daemon mode, manual check
  of keyboard use / Ctrl+C in the shell, a Linux/macOS run. `drafts/phase2-plus/` was removed
  (2026-12-10, moved to the Recycle Bin at the student's request; it was fully superseded).

| Phase | Week | Scope |
|---|---|---|
| 1 | 1 | Maven setup, WorkloadRunner, OsProcessRunner, logs, ProcessIdentity — DONE (verified on Windows) |
| 2 | 2 | Lifecycle state machine, ProcessManager/Registry, file persistence, interactive CLI shell — DONE (verified on Windows) |
| 3 | 3 | Restart strategies, RecoveryManager, HealthChecker, ReconciliationEngine — DONE (verified on Windows) |
| 4 | 4 | Virtual clock, discrete-event SimulationEngine, SimulatedRunner, nodes, 3 schedulers — DONE (verified on Windows) |
| 5 | 5 | ChaosInjector (6 scenarios), MetricsCollector — DONE (verified on Windows) |
| 6 | 6 | Events + append-only event log, IncidentManager, IncidentReplayEngine — DONE (verified on Windows) |
| 7 | 7 | PolicyEvaluator, CSV/JSON reports, RecommendationEngine, integration tests — DONE (verified on Windows) |
| 8 | 8 | Fixes, experiments, diagrams, docs; optional JavaFX dashboard — DONE (verified on Windows; dashboard built afterwards as the desktop app) |

## Environment (developer machine)
- Windows; JDK 25 at `C:\Program Files\Java\jdk-25` (compiles with `--release 21`).
- Maven may not be on PATH: use `powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 <goals>`.
- Python is `python` / `py` on Windows (not `python3`).
- Windows `Process.destroy()` is forceful (no graceful SIGTERM).

## Commands
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test          # all tests
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=OsProcessRunnerTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package # jar + tests
java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell                # main mode (Phase 2)
Get-Content samples\phase2-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo
Get-Content samples\phase3-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo3
java -jar target\containercraft-0.1.0-SNAPSHOT.jar run --name flaky-py -- python samples\flaky.py
java -jar target\containercraft-0.1.0-SNAPSHOT.jar simulate                  # Phase 4, offline
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare-schedulers
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chaos --scenario crash:target=svc-1-1,at=30s   # Phase 5
Get-Content samples\phase5-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo5
Get-Content samples\phase6-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo6   # Phase 6
java -jar target\containercraft-0.1.0-SNAPSHOT.jar incidents --data cc-demo6
java -jar target\containercraft-0.1.0-SNAPSHOT.jar incident replay INC-001 --data cc-demo6
Get-Content samples\phase7-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo7   # Phase 7
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare --scenario repeated-failure:target=svc-1-1,times=8,every=5s,at=1m --runs 5
java -jar target\containercraft-0.1.0-SNAPSHOT.jar recommend --report reports\<id>.json
java -jar target\containercraft-0.1.0-SNAPSHOT.jar report
powershell -ExecutionPolicy Bypass -File .\experiments\run-experiments.ps1   # Phase 8 (results folder must not exist)
java -jar target\containercraft-0.1.0-SNAPSHOT.jar gui --data cc-gui-demo     # desktop app
powershell -ExecutionPolicy Bypass -File .\packaging\build-installer.ps1 -Type app-image   # dist\ContainerCraft\ContainerCraft.exe
powershell -ExecutionPolicy Bypass -File .\packaging\build-installer.ps1                   # dist\*.msi (needs WiX)
java -jar target\containercraft-0.1.0-SNAPSHOT.jar chart experiments\results\E1-transient-crash-loop.json
```
Several test classes: `"-Dtest=ClassA,ClassB"` (commas; `+` is only for method names).

## Decisions already made (do not silently change)
1. CLI: interactive shell (`containercraft shell`) keeps one JVM alive for supervision; one-shot
   commands only for offline file-reading tasks (incidents, compare, recommend, report). Daemon optional.
   (Implemented in Phase 2 as recommended; the student asked to proceed on this basis.)
2. The append-only event log is the source of truth; process records/incidents are projections.
   Workload configs are stored separately (they are user input, not events).
3. Real mode has one logical node `local`; schedulers matter only in simulation.
4. Lifecycle = `LifecycleState` enum + `EnumMap` transition table, not one class per state.
5. Strategies return a `RestartDecision` (RESTART after delay / WAIT until / GIVE_UP); GIVE_UP -> CRASH_LOOP.
6. `ExitInfo.stopRequested` is set BEFORE signalling a process; a requested stop is never a failure.
7. Simulation = single-threaded discrete-event loop on a virtual clock (`TimeProvider`); no real
   sleeping or executors inside simulation; seeded randomness.
8. Replay re-applies external failure conditions (a failure model), never old restart decisions.
9. Persistence: files only. Event log = JSON Lines with sequence number + CRC32; truncate a corrupt
   last line on recovery. Jackson 2.17.2 added in Phase 2 (+ maven-shade-plugin for `java -jar`).

## Hard rules (from the spec)
- Never kill arbitrary processes; only ones ContainerCraft launched and registered.
- Validate saved process identity with PID + start time (`ProcessIdentity`).
- Async exit callbacks must never overwrite a deliberate STOPPED state.
- Never auto-restart a manually stopped workload.
- Never claim isolation or CPU/memory enforcement. Label simulated values as estimates.
- Never fabricate experiment results; tables/charts only from real output.
- No Spring Boot, databases, Docker, Kubernetes, Python/Node backends. Core stays Java.
- Do not claim it is machine learning; the recommender is metrics-driven.

## How to work (the student's required workflow)
1. One phase at a time. Before coding: explain the phase architecture and dependencies.
2. Complete files with package declarations and imports, never fragments.
3. Explain every important class, interface and method in simple English.
4. Give exact build/test commands and expected output; RUN the tests and show real results.
5. Unit tests for important behaviour. Identify thread-safety and OS-specific issues.
6. Never change existing architecture silently; explain why before editing an existing file.
7. Never claim code was tested unless it was actually executed.
8. On errors: find the root cause before fixing.
9. Avoid over-engineering; keep it achievable in 8 weeks.
10. Each phase ends with `docs/0N-PHASE-N.md` in this format:
    A Objective, B Architecture, C Class responsibilities, D Code, E File locations,
    F Build commands, G Test commands, H Expected output, I Common errors, J Completion checklist.
11. Update the status table in this file and in README.md at the end of each phase.

## Code conventions
- Package root `com.containercraft`; follow the package layout in `docs/SPEC.md` section 22.
- Immutable value types as records; builders for configs; `Optional` for "not applicable".
- Inject `TimeProvider` instead of calling `Instant.now()`.
- Tests: JUnit 5; child-process tests launch `testapps.TestApp` via `JavaCommand.of(...)`;
  always wait with timeouts; clean up processes in `@AfterEach`.
- Tests must tolerate a `Picked up JAVA_TOOL_OPTIONS` line on stderr.
- Locking: change a `ProcessInstance` only inside `synchronized (instance)`; never call a blocking
  `RunHandle.stop()` or notify listeners while holding that lock.
- Windows PowerShell pipes a UTF-8 BOM before piped text; the shell strips it (keep that).
- Phase 3: automatic actions (scheduled restarts, health checks, reconciliation) run on ONE control
  thread (`TaskScheduler`); every callback re-checks the instance generation and state under the lock.
  User actions that add/start/remove slots hold `Workload.lock()`; the reconciler only `tryLock()`s.
- Recovery tests use `ManualScheduler` (virtual time) + `FakeRunner` from src/test; no real sleeping.
- Phase 4: simulation classes are single-threaded (the engine enforces it). Randomness per run is
  seeded from (seed, instance id, run number) so strategies can be compared fairly. A simulated run
  frees its node BEFORE completing its exit future (callbacks run inline). Every output that shows
  CPU/memory must say "simulated estimates".
- Phase 5: MetricsCollector never trusts listener arrival order; it replays each instance's own
  history (and catches up again before every report). Chaos acts only via `Simulation.kill` /
  `ProcessManager.kill` so the restart strategy decides. Real-process chaos = `chaos-crash` with
  `--confirm` only. Not applicable metrics print `-`, never 0. Time stopped by hand (every instance
  STOPPING/STOPPED) is neither downtime nor observed time (changed 2026-12-15 at the student's request).
- Phase 6: every lifecycle change goes through `LifecycleEventBridge` (reads instance history: true
  order, exactly once). The log is only appended; only a damaged LAST line may be cut off, anything
  else -> `CorruptEventLogException`, refuse to start. Incidents are never stored: recompute with
  `IncidentManager` (offline "now" = last event; `WORKLOAD_RESTORED` closes the previous run's open up
  periods and open incident). Replay re-applies conditions only (manual starts in an incident are
  conditions too): chaos/OOM causes
  = external kills at recorded times, other causes = uptime model; never replay old decisions.
  Simulated event ids are `sim-N` (deterministic), real ones UUIDs. `EventLog.append` survives thread
  interrupts (FileChannel closes on interrupt: flag cleared for the write, reopen + cut half line + retry)
  and refuses writes after `close()` (`EventLog.ClosedException`, noted once by EventRecorder).
- Phase 7: every strategy gets the same scenario and seeds (`seed+k`); replays run once (deterministic).
  Score = weighted min-max normalized (downtime, wasted restarts, success rate); a metric missing for
  any strategy is dropped for all; ties -> current strategy. Never apply a recommendation without
  `approve`; `approve` goes through `setStrategy(..., reason)`; the pending lock is never held while
  taking other locks. Report times are whole milliseconds; reports are never overwritten.
- GUI: never touch the service on the JavaFX thread; slow work goes through `BackgroundJobs`, results
  come back on the FX thread; events reach the UI via `SupervisorConnection.events()` (Platform.runLater).
  Style only with AtlantaFX color variables in `ui/app.css`; the palette lives ONLY in the two token blocks
  at its top (`.theme-light`, `.theme-dark`), rules below use variables. New dialogs: `Dialogs.styleLike`.
  Shapes: cards 16, inner items 12, controls 10, pills 999. Don't use AtlantaFX `Card` for wrapping
  text (it clips); use a VBox with class `panel`. Wrapping labels need `setMinHeight(USE_PREF_SIZE)`.
  Review the design with `java -Dcc.snapshots=DIR -jar ... gui --data cc-gui-demo` (renders every
  page in both themes to PNG and exits; restores the saved theme). Computer-use cannot attach to java.exe,
  but it can control the installed ContainerCraft.exe (build it with packaging\build-installer.ps1).
  Add `-Dcc.snapshots.wait=30` to let live data build up first; scrolling pages also get `*-full.png`.
  Pages read data only from `LiveData` snapshots; actions go through `WorkloadActions` (confirm, background,
  toast, refreshNow). Logic worth testing goes into `ui/model` (pure, no JavaFX). Canvas drawings take
  theme colors from hidden probe regions styled in app.css (see DottedWaves). JavaFX CSS takes ONE
  font family (no fallback lists): `.mono` uses "Consolas". Bold text: family "Plus Jakarta Sans" + bold; big titles: family "Plus Jakarta Sans ExtraBold" with NORMAL weight (only these two styles are bundled; never regular text).
  Icons: `new LucideIcon(Lucide.X, size)`; the stroke color is the looked-up color `-cc-icon` (set it on a
  container or the icon's style class in app.css; buttons use `-color-button-fg`). New icon = copy the SVG
  from Lucide into `ui/icons/` and add a `Lucide` constant (LucideIconTest checks every file loads).
- Phase 8: charts are generated only from report files (`chart`), never by hand; every chart footer
  says "Simulated". Scheduler "CPU-USE" = average of per-node ratios (nodes differ in size), not
  cluster-wide share. In Windows PowerShell 5.1 scripts write UTF-8 without BOM via
  `[System.IO.File]::WriteAllLines`, and native stderr (e.g. `java -version`) needs `Continue`.
