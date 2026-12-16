# Desktop App (GUI) — Container Craft for Windows

## A. Objective

Spec Module N asks for an optional JavaFX dashboard; after Phase 8 the student asked for a full desktop
application "where I can click, view the graphs and do the operations", with a very good UI/UX and a
Windows installer. Built in five steps:

1. **Foundation:** window frame, connection to the supervisor, background jobs, light/dark theme,
   Settings, one supervisor per data folder (shell or app).
2. **Dashboard and Workloads:** live tiles, chart and events; deploy, start, stop, restart, scale,
   change strategy, remove, live logs.
3. **Incidents and Policy comparison:** incident list, time strip, timeline, simulated replay;
   strategy comparison, recommendation, Approve/Reject.
4. **Chaos Lab, Nodes and Reports:** simulated chaos experiments and strategy comparisons, a confirmed
   real-process crash; simulated nodes and scheduler comparison; every saved report with charts.
5. **Polish and delivery:** app icon, installed-app paths, this document, the installer script.

Design choices made by the student along the way: JavaFX + AtlantaFX (not React: the core stays Java),
Lucide icons, the lavender reference design ("use little color"), a black dark theme, Plus Jakarta Sans
for bold text, a neon "Container Craft" in the sidebar and a silk headline on the Dashboard, the greeting
"Good evening, Katir".

The GUI adds no new behaviour to the supervisor: every action goes through `OrchestrationService`
exactly as the shell's commands do, and every simulated number is labelled as an estimate.

## B. Architecture

```
ContainerCraft gui ──> GuiLauncher ──> ContainerCraftApp (JavaFX Application)
                                          │
                 ┌────────────────────────┼──────────────────────────────┐
                 v                        v                              v
        SupervisorConnection          LiveData                     BackgroundJobs
        opens/closes the service      polls list()+metrics()       every slow call off the FX
        on a worker thread; events    every 2 s on its own thread; thread; status bar progress
        -> ObservableList (FX thread) Snapshot -> FX thread         + Cancel; toasts on errors
                 │                        │                              │
                 └──────────────┬─────────┴──────────────┬───────────────┘
                                v                        v
                       MainWindow (sidebar, top bar, page area, status bar; responsive)
                                │
   Dashboard · Workloads · Nodes · Chaos Lab · Incidents · Policy comparison · Reports · Settings
                                │                                │
                   ui/model (pure Java, unit-tested)      ui/components (charts, cards, effects)
                                │
        OrchestrationService · IncidentManager/ReplayEngine · PolicyEvaluator/RecommendationEngine
        SimulationSetup/ChaosInjector/SchedulerComparison · ComparisonReport/SchedulingReport/ChartCli
```

Rules that hold everywhere:

- **Never call the service on the JavaFX thread.** Reads go through `LiveData` snapshots or
  `BackgroundJobs.quiet`, actions through `BackgroundJobs.run` (status bar, Cancel, toast).
- **Logic worth testing lives in `ui/model`** (no JavaFX): labels, filters, forms, chart bars, the
  simulation runners. Pages only lay things out.
- **Style only with variables.** `app.css` starts with two token blocks, `.theme-light` and
  `.theme-dark`, that redefine AtlantaFX's `-color-*` variables plus the app's `-cc-*` tokens; every
  other rule uses variables, so both themes always match. `ThemeManager.track` puts the class on the
  scene root, `Dialogs.styleLike` on dialogs.
- **Simulation runs stay on one thread** (the engine's rule): a run is done entirely inside one
  background job and returns plain records (`SimRuns`).

## C. Class responsibilities

| Class | Responsibility |
|---|---|
| `ContainerCraftApp` | Starts the app: fonts, theme, connection, window icon, initial data folder, close confirmation, snapshot mode. |
| `SupervisorConnection` | Opens/closes the `OrchestrationService` for a folder off the FX thread; exposes state, events, startup notes. |
| `LiveData` | Polls workloads and metrics every 2 s; publishes a `Snapshot` and keeps a 300-sample `History`. |
| `BackgroundJobs` | Runs work on a worker thread with progress and Cancel; `quiet` for silent reads. |
| `WorkloadActions` | Start/stop/restart/scale/strategy/remove with confirmation, background job, toast, refresh. |
| `ThemeManager` | Light/dark, reduce motion, the user's name; remembered in Java preferences. |
| `AppPaths` | Default data folder and samples folder for the project-run and the installed app. |
| `Fonts` | Loads the bundled Plus Jakarta Sans Bold/ExtraBold. |
| `MainWindow` | Sidebar (compact below 1180 px), top bar, pages (created on first use), status bar, supervisor states, page fade. |
| `Snapshots` | Developer option: renders every page in both themes (and narrow) to PNG. |
| `pages/*Page` | One class per screen; `ReportView`, `Metric`, `FormGrid` are shared pieces. |
| `components/*` | `LucideIcon`, `StatTile`, `Sparkline`, `InstancesChart`, `EventTimeline`, `IncidentStrip`, `HBarChart`, `NodeCard`, `ResponsiveColumns`, `StatusPill`, `EmptyState`, `DottedWaves`, `SignalType` (neon), `MeshLettering` (silk). |
| `model/*` | `FleetSummary`, `History`, `DeployForm`, `WorkloadStatus`, `EventText`, `IncidentView`, `ReplayRows`, `PolicyForm`, `PolicyCharts`, `ChaosForm`, `SimRuns`, `ReportModel`. |

## D. Code (the important parts)

- **Pages read, actions act.** A page listens to `ctx.live().snapshot()` and redraws; a button calls
  `WorkloadActions` or a job: `ctx.jobs().run("Comparing...", p -> service.recommend(...), this::show, toastError)`.
- **Recommendations are never applied silently.** Policy comparison shows the pending recommendation;
  Approve asks for confirmation and calls `approveRecommendation()` (which goes through
  `setStrategy(..., reason)`), Reject calls `rejectRecommendation()`.
- **Real chaos is separate and confirmed.** Chaos Lab experiments run only in the simulation; the
  "Real processes" card calls `chaosCrash(id, true)` after a confirmation, for instances the app launched.
- **Cancellable simulations.** `SimRuns` runs virtual time in 20 steps, reporting progress and checking
  `cancelled()` between steps.
- **Responsive layout.** `ResponsiveColumns` re-lays its children when its width crosses a breakpoint
  (tiles 4 → 2 → 1, Dashboard columns stack below 860 px); split pages stack below 900 px.
- **Icons and effects without web code.** Lucide SVGs are parsed into `SVGPath` strokes colored by the
  looked-up color `-cc-icon`; the neon flicker is a `Timeline` per letter; the silk headline draws the
  text in 2 px strips moved by sine waves, with sheen/shadow from the slope, on a `Canvas`.

## E. File locations

```
src/main/java/com/containercraft/ui/            app, connection, jobs, theme, paths, window
src/main/java/com/containercraft/ui/pages/      the screens
src/main/java/com/containercraft/ui/components/ reusable controls, charts and effects
src/main/java/com/containercraft/ui/model/      testable view-models
src/main/resources/com/containercraft/ui/       app.css, icons/ (Lucide, ISC), fonts/ (OFL), appicon/
src/test/java/com/containercraft/ui/            ViewModelTest, Step3ModelTest, Step4ModelTest, AppPathsTest,
                                                LucideIconTest, ResponsiveColumnsTest
packaging/                                      build-installer.ps1, containercraft.ico, MakeIcon.java, make-icon.py
docs/screenshots/gui-*/                         screenshots of every step
```

## F. Build commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
java -jar target\containercraft-0.1.0-SNAPSHOT.jar gui --data cc-gui-demo
powershell -ExecutionPolicy Bypass -File .\packaging\build-installer.ps1 -Type app-image   # no WiX needed
powershell -ExecutionPolicy Bypass -File .\packaging\build-installer.ps1                   # .msi, needs WiX
```

The installer: `dist\ContainerCraft-<version>.msi`, now 0.1.2 (per-user install, no administrator rights,
Start menu entry, desktop shortcut, folder choice). The app image: `dist\ContainerCraft\ContainerCraft.exe`.
Both bring their own Java runtime (only the modules `jdeps` found), about 88 MB installed. The installed
app keeps its data in `%USERPROFILE%\ContainerCraft\data`; the samples are in `<install>\app\samples`.

WiX used on the development PC: the official WiX 3.14.1 binaries
(`https://github.com/wixtoolset/wix3/releases/download/wix3141rtm/wix314-binaries.zip`, 41.3 MB, SHA-256
`6AC824E1642D6F7277D0ED7EA09411A508F6116BA6FAE0AA5F2C7DAA2FF43D31`; the tools are not Authenticode-signed),
unpacked into `%USERPROFILE%\.wix\wix314`. Delete that folder to remove it.

Regenerating the icon (only if it changes):
```powershell
java -cp target\containercraft-0.1.0-SNAPSHOT.jar packaging\MakeIcon.java icon-out
python packaging\make-icon.py icon-out
```

## G. Test commands

```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=ViewModelTest,Step3ModelTest,Step4ModelTest,AppPathsTest"
# design review: every page in both themes (+ narrow) as PNG, then exit
java "-Dcc.snapshots=snaps" "-Dcc.snapshots.wait=20" -jar target\containercraft-0.1.0-SNAPSHOT.jar gui --data cc-gui-demo
# ... with a replay, a comparison, a chaos run and a node simulation first (writes a report into the folder)
java "-Dcc.snapshots=snaps" "-Dcc.snapshots.wait=20" "-Dcc.snapshots.demo=true" -jar target\containercraft-0.1.0-SNAPSHOT.jar gui --data cc-gui-demo
```

## H. Expected output

- `mvn-local.ps1 clean package`: `Tests run: 309, Failures: 0, Errors: 0`, `BUILD SUCCESS`. Expected
  noise in the output: Maven's own `sun.misc.Unsafe` warning (JDK 25), JavaFX's `System::load` warning in
  the GUI tests, and `event listener failed: ... boom` (a test that checks one failing listener cannot stop
  the others).
- Snapshot mode writes 30–32 PNGs (`dark-01-dashboard.png` ... `narrow-light-02-workloads.png`,
  `*-full.png` for scrolling pages, `*-replay.png` for Incidents, `*-dashboard-hover.png` with every tile's
  trend value shown) and exits with code 0.
- The app image's `ContainerCraft.exe gui --data DIR` starts the app with its own runtime (checked in
  snapshot mode: 28 PNGs, exit code 0).

## I. Common errors

| Symptom | Cause and fix |
|---|---|
| "This folder is used by another ContainerCraft" | A shell or another app supervises it (lock file). Close it, or choose another folder. |
| An example fails to start | It needs `python` (ticker, flaky) or `java` (Hello) on PATH; the installed app's own Java is not on PATH. |
| Text cut off ("Crash lo...") | A control without `setMinWidth(USE_PREF_SIZE)`; pills and buttons set it. Review with snapshot mode. |
| Editable combo box reads empty | Its editor is filled only once shown: read it with `FormGrid.text(combo)`. |
| Colors wrong in a dialog | The dialog was not styled: call `Dialogs.styleLike(pane, owner)`. |
| A font falls back to the system font | JavaFX CSS takes one family; ExtraBold is its own family with normal weight. |
| `build-installer.ps1`: "WiX Toolset was not found" | Unpack the official `wix314-binaries.zip` into `%USERPROFILE%\.wix\wix314` (the script finds it there; no admin rights), or install WiX 3.14 (needs admin + .NET 3.5); or use `-Type app-image`. |
| `winget install WiXToolset.WiXToolset` fails | It needs administrator rights and the .NET Framework 3.5 feature; use the binaries zip instead. |
| `msiexec` exit code 1638, nothing installed | The .msi has the same version as the installed one. Raise `$version` in `packaging\build-installer.ps1` and rebuild; a higher version upgrades in place (fixed upgrade id). |
| Computer-use tools cannot click the app | They cannot attach to `java.exe`; they can control the installed `ContainerCraft.exe` (keyboard for pop-up menus). |
| The installed app opens a project folder | Older builds shared the "last folder" preference with `java -jar ... gui`; now the installed app keeps its own (`installed.lastDataDir`). |

## J. Completion checklist

- [x] All 8 screens implemented (spec Module N: dashboard, workloads, nodes, chaos, incidents, policy) + Reports, Settings
- [x] Every service call off the FX thread; destructive actions confirmed; recommendations only via Approve
- [x] Simulated values labelled as estimates; no isolation or enforcement claimed; "not machine learning" stated
- [x] Light and black dark theme from one set of tokens; responsive down to 780 px; reduce motion
- [x] View-models unit-tested (309 tests in total pass, 2026-12-15)
- [x] Every page reviewed in both themes from rendered snapshots; layout bugs fixed
- [x] App icon; installed-app data and samples folders; app image built and started
- [x] `.msi` built (2026-12-13). Final build 2026-12-15: `dist\ContainerCraft-0.1.2.msi`, 38.1 MB, SHA-256
      `FFD13031B5370A31FA17716974733E43C0861A9F9ED2CDEB6329AFB387AA0F22`. It is installed (an upgrade over 0.1.1;
      Windows lists only 0.1.2; user data kept). Each new .msi needs a higher `$version` in `build-installer.ps1`:
      the same version gives error 1638 and installs nothing.
- [x] Installed and tested on Windows (2026-12-14), quiet install from a non-administrator session: 157 files in
      `%LOCALAPPDATA%\ContainerCraft`, Start menu group "Container Craft" + desktop shortcut, entry in Settings > Apps;
      uninstall removes the program and shortcuts and keeps `%USERPROFILE%\ContainerCraft\data`.
- [x] Clicked through by hand in the installed app (computer-use can control `ContainerCraft.exe`, not `java.exe`):
      Deploy dialog + "flaky" example from `<install>\app\samples` -> live restarts with backoff, Dashboard tiles and
      chart update; Workloads live log; Stop with confirmation; Incidents shows INC-001 (Abandoned by the manual stop),
      time strip, simulated replay matching the recording (5 failures, 4 restarts, 21.9 s vs 21.8 s); after an app
      restart the manually stopped workload stayed stopped. Not clicked: Chaos Lab, Nodes, Reports, Policy.
- Two bugs found by this test and fixed: the installed app shared the project-run app's "last folder" preference
  and opened the project's `cc-gui-demo` (now its own key, `AppPaths.lastDirKey`); the Logs toolbar was squeezed to
  "std...", "F..." on a narrower pane (controls keep their width, only the info text shortens).
- Seen while testing: `CloseMainWindow()` from PowerShell did not close the app (probably sent to a hidden JavaFX
  helper window); Alt+F4 closed it normally. The title-bar × button was not tested (it was off-screen).

### Full hand test, 2026-12-15 (installed 2026-12-14 build)

Clicked in the installed app: every page. Dashboard (tiles, chart, Needs attention + Start again); Workloads
(start, backoff -> crash loop, logs, events, configuration, scale 1 -> 2, a bad strategy gives a clear
error, restart and remove with confirmation, filter); Deploy dialog; Incidents + replay; Policy (compare,
Why, charts, Approve); Chaos Lab (experiment, compare, SVG export, confirmed real crash); Nodes; Reports;
Settings (themes, name, reduce motion, About); narrow layout; title-bar ×. The installation was not
tested again (the student excluded it).

Bugs found and fixed in the source (17):

| Bug | Fix |
|---|---|
| A workload stopped by hand kept adding Dashboard downtime | `FleetSummary` sums downtime over running workloads only. The caption says time stopped by you counts. |
| Instances tab said "scaled to 0" for a stopped workload | It now says "the workload is stopped" |
| "recovered" after every restart | "running again" (recovered = stable for 30 s) |
| Logs with Follow opened at the top | Scroll after the text is laid out (`Platform.runLater`) |
| Deploy dialog: no padding; error lines pushed the buttons out | `.deploy-dialog` padding; the window grows to fit, within the screen |
| Crash-loop card said "gave up after 10" with attempts=5 | It no longer guesses the count |
| Replay ignored Start pressed after a crash loop ("2 of 5 checks differ") | Manual starts recorded and repeated (Phase 6 rule 8) |
| Mouse wheel stuck over tables in Chaos Lab, Nodes and Reports | `ReportView.table` passes vertical scrolls to the page |
| Strategy charts highlighted the recommended strategy, even where it was worst | Each chart highlights its own best value; a tie highlights nothing |
| Chaos Lab instance box blank after a crash | Custom button cell shows the prompt |
| The window was taller than the screen (title bar and × above the top) | The first size fits the screen's usable area |
| "on the left" hint was wrong in the stacked layout | Neutral wording |
| Filter: no empty message, case-sensitive | Message + case-insensitive |
| A replay said "recorded downtime 0ms" after the app had been killed once | Phase 6 rule 7 (found by the snapshot check) |
| Tile trend lines showed no values (student's request) | Hover, click or touch shows time + value |
| Time a person stopped a workload counted as downtime | Student's decision: `MetricsCollector` pauses observation while every instance is stopped (docs/05-PHASE-5.md) |
| Tile trend values were hard to hit: the tile row jumped about 20 px whenever the header text changed between one and two lines (every restart) | The header keeps room for two lines; each trend sits at the bottom of its tile; hovering, clicking or touching anywhere on a tile shows the value |

The fixes are checked with unit tests (309 pass) and rendered snapshots. Version 0.1.2 was installed and
checked by hand:
- the window fits the screen;
- all four tile values appear on hover and on click;
- the tile row stays still;
- stop -> 55 s -> start left availability unchanged (68.0% -> 68.2%; the stopped time did not count);
- the × button closes cleanly (the last events are "shutdown" stops; no processes left).

Note for testing with computer-use: the Claude desktop window overlapped the right part of the screen. It was
masked in screenshots, so mouse moves there went to it and not to the app (checked with `WindowFromPoint`).
Move the app (e.g. Win+Left) before testing that area.

