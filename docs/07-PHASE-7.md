# Phase 7 — Policy Evaluation, Reports, Recommendation and Integration Tests

## A. Objective

1. **What-if policy evaluation (spec Module K).** A `PolicyEvaluator` compares restart strategies under
   identical simulated conditions. Conditions are either a chaos experiment or the replay of a
   recorded incident. It repeats chaos experiments over several seeds (spec section 25) and reports:
   - MTTR and median recovery time;
   - total downtime and availability;
   - restart count, wasted restarts and crash-loop frequency;
   - recovery success rate.
2. **Structured reports in CSV and JSON**, including the scheduling metrics: node utilization, load
   imbalance, placement success rate and scheduling latency.
3. **Recommendation engine (spec Module L).** It scores strategies with configurable weights over
   normalized metrics, handles missing metrics, and explains its choice. It is metrics-driven, not
   machine learning.
4. **User approval.** A recommendation changes a workload's strategy only after `approve` in the
   shell. The recommendation, the change and the user's answer are recorded as events.
5. **Integration tests.** The whole path runs with real processes: crash, incident, replay,
   evaluation, recommendation, approval, and persistence across a restart.

Charts are Phase 8. The CSV files written here are their input.

## B. Architecture

```
                    EvaluationScenario  (interface: run(strategy, seed) -> RunMetrics)
                     ^                     ^
        ChaosScenario (chaos pkg)    IncidentScenario (incident pkg)
        SimulationSetup + ChaosInjector   IncidentReplayEngine (Phase 6), model extracted once
                     \                     /
                      PolicyEvaluator: same scenario, same seeds, every strategy
                                 |
                          ComparisonReport --write--> <id>.json, <id>.csv, <id>-runs.csv
                                 |          <--read--- (recommend --report, report)
                          RecommendationEngine (Weights) -> Recommendation (+ explanation)
                                 |
     shell: recommend <w> -> OrchestrationService.recommend  (writes <data>/reports/, RECOMMENDATION_MADE)
            approve       -> setStrategy(w, s, "approved recommendation ...")  (STRATEGY_CHANGED,
                             RECOMMENDATION_APPROVED)      reject -> RECOMMENDATION_REJECTED
     offline: compare / recommend / report  (files only, never change a running supervisor; decision 1)
     compare-schedulers --report-dir  -> SchedulingReport (CSV/JSON)
```

### Fairness of the comparison
- **Same conditions:** every strategy runs the same scenario object with the same seeds
  (`seed, seed+1, …`). Every run builds a fresh simulation, so differences come only from the
  strategies' own restart decisions (decision 8).
- **Chaos runs:** run *k* uses simulation seed `seed+k` and chaos seed `chaosSeed+k`. Run 1 is
  therefore exactly the Phase 5 `chaos` command with the same options. Checked in section H.
- **Incident replays:** these have no random parts, so the evaluator runs them once per strategy and
  says so in a note.

### Definitions (how runs are combined)
| Value | Definition |
|---|---|
| per run | the Phase 5 metrics of all workloads added up (chaos), or the replayed incident's figures (incident): downtime from the first failure, recovery = start → all failed instances up, success = RESOLVED within 5 min |
| mean downtime / availability / failures / restarts / wasted / crash-loop entries | average over the runs; min and max downtime are reported too |
| MTTR, median recovery | over **all** recovery times of all runs together (a run with many recoveries counts more) |
| recovery success rate | all recoveries within 5 min ÷ all decided episodes of all runs; `-` if nothing was decided |
| scheduling metrics | from Phase 4 `SchedulerComparison`. Utilization and imbalance are simulated estimates. Latency is real measured time (`System.nanoTime` around each placement), so it differs a little between runs. |

All times are kept to the millisecond, the resolution of the files (see I for why).

### Recommendation score
```
score = ( w_recovery   * N(mean downtime,         lower is better)
        + w_efficiency * N(mean wasted restarts,  lower is better)
        + w_success    * N(recovery success rate, higher is better) ) / (sum of the weights used)
```
- **Normalization N** is min–max over the strategies in the report: best = 1, worst = 0, linear in
  between. If all strategies have the same value, all get 1, because that metric cannot decide.
  The score is therefore 0..1 and only ranks the strategies of that one report.
- **Weights:** `balanced` = 0.4 / 0.3 / 0.3 (the default). The other objectives are
  `lowest-downtime`, `fewest-restarts`, `highest-success`, or any three numbers. Only their ratio
  matters.
- **Missing or incomparable metrics:** a metric is scored only if *every* strategy has a value. The
  success rate is missing when no episode was decided. A missing metric is left out for all
  strategies, the remaining weights are rescaled, and the explanation says so. A metric with weight
  0 is left out too. If nothing remains, no recommendation is made.
- **Ties** (equal to 9 decimals) go to the current strategy (no needless change), then to fewer
  mean restarts, then to report order.
- **Explanation:** it says, per metric, whether the winner is best, tied, or trades it off (naming
  the best one and its value). It compares the winner with the current strategy. It warns when the
  top two are within 0.05 ("weak evidence") and when no strategy recovered at all (a restart
  strategy cannot fix a fault that never ends). It also states the number of runs and that this is
  a weighted score, not machine learning.

### Approval (spec: "require user approval before changing a workload's active recovery policy")
1. **`recommend <workload>`** in the shell replays the workload's latest incident, or the one given
   with `--incident`. It replays under the recorded strategy, the current one, and the alternatives:
   the defaults or `--compare`. It writes the report to `<data>/reports/`, prints the
   recommendation, and publishes `RECOMMENDATION_MADE`. If the recommendation differs from the
   current strategy, it is kept as **pending**. Nothing changes yet.
2. **`approve`** applies it through the existing `setStrategy`, with the reason
   `approved recommendation <report id>`. That publishes `STRATEGY_CHANGED`, then
   `RECOMMENDATION_APPROVED`. The strategy is saved in `workloads.json` and survives restarts.
   Approve is refused if nothing is pending, or if the strategy was changed by hand after the
   recommendation. In that case the recommendation is out of date.
3. **`reject`** discards it and publishes `RECOMMENDATION_REJECTED`.
4. **Offline `recommend`** only prints. Applying needs the running supervisor (decision 1).

## C. Class responsibilities

| Class | Package | Responsibility |
|---|---|---|
| `EvaluationScenario` | evaluation | Interface (Strategy pattern): `kind`, `describe`, `configuration`, `deterministic`, `run(strategy, seed)` |
| `RunMetrics` | evaluation | One run's numbers (record); `of(seed, workloadMetrics, injected)` adds workloads up; `successRate`, `availability` |
| `StrategyResult` | evaluation | One strategy over all runs; means, min/max, pooled MTTR/median/success |
| `PolicyEvaluator` | evaluation | Runs every strategy with the same seeds; validates; builds the report; notes |
| `ComparisonReport` | evaluation | Immutable report; `format`, `toCsv`, `runsCsv`, `toJson`, `fromJson`, `read`, `write` (never overwrites), `freeId` |
| `SchedulingReport` | evaluation | CSV/JSON of the scheduler comparison |
| `Weights` | evaluation | Validated weights; named objectives; `parse` |
| `RecommendationEngine` | evaluation | Score, normalization, missing metrics, ties, explanation; `Recommendation.format` |
| `ChaosScenario` | chaos | Chaos experiment on the `SimulationSetup` test bed as a scenario |
| `IncidentScenario` | incident | Replay of a recorded incident as a scenario |
| `SimulationSetup` | simulation | The standard simulated test bed (moved out of the CLI) |
| `EvaluationCli` | cli | Offline `compare`, `recommend`, `report` |

### Changed existing classes (and why)
| Class | Change | Why |
|---|---|---|
| `WorkloadMetrics` | + `recoveryTimes` (sorted list) | an exact median over several runs needs the individual times |
| `MetricsCollector` | passes the recovery times | same |
| `SimulationCli` | `Options.build` now delegates to `SimulationSetup`; `Options` is package-visible; `compare-schedulers --report-dir/--id` | the evaluator builds exactly the same simulations as `chaos`, not a copy |
| `OrchestrationService` | + `setStrategy(name, strategy, reason)`; `recommend`, `approveRecommendation`, `rejectRecommendation`, `pendingRecommendation` | approval through the existing path, recorded with its reason |
| `EventType` | + `RECOMMENDATION_MADE`, `_APPROVED`, `_REJECTED` | audit trail of policy changes |
| `IncidentManager` | + `currentStrategy(events, workload)` | offline `recommend` reads the current strategy from the log (source of truth) |
| `IncidentReplayEngine` | `DEFAULT_ALTERNATIVES` moved here from `IncidentCli` | shared by the shell and the offline commands |
| `Command`, `CommandParser`, `CLIApplication`, `ContainerCraft` | + `recommend`, `approve`, `reject` (shell); `compare`, `recommend`, `report` (offline); help and usage | commands |

### Important methods explained
- **`PolicyEvaluator.evaluate`**:
  1. checks the strategies and drops duplicates;
  2. chooses the seeds (one if the scenario is deterministic);
  3. calls `scenario.run` for every strategy and seed;
  4. wraps the results in a report with the scenario's configuration and the notes.
- **`RecommendationEngine.recommend`**:
  1. decides which metrics can be scored;
  2. finds the minimum and maximum of each;
  3. normalizes, weights and sums;
  4. sorts with the tie rules;
  5. writes the explanation sentences.
- **`OrchestrationService.approveRecommendation`**: takes the pending recommendation under a small
  lock of its own and releases it. Then it checks that the strategy is unchanged and calls
  `setStrategy`. Thread safety: user actions take a workload lock and then the service monitor
  (`saveWorkloads`), so `approve` must never hold the service monitor while taking a workload lock.
  The separate lock avoids that deadlock.

## D/E. Code and file locations
```
src/main/java/com/containercraft/
  evaluation/EvaluationScenario.java, RunMetrics.java, StrategyResult.java, PolicyEvaluator.java   NEW
  evaluation/ComparisonReport.java, SchedulingReport.java, Weights.java, RecommendationEngine.java  NEW
  chaos/ChaosScenario.java, incident/IncidentScenario.java, simulation/SimulationSetup.java         NEW
  cli/EvaluationCli.java                                                                           NEW
  evaluation/WorkloadMetrics.java, MetricsCollector.java, control/OrchestrationService.java,
  events/EventType.java, incident/IncidentManager.java, IncidentReplayEngine.java,
  cli/SimulationCli.java, IncidentCli.java, Command.java, CommandParser.java, CLIApplication.java,
  ContainerCraft.java                                                                              changed
src/test/java/com/containercraft/
  evaluation/RecommendationEngineTest.java (6), ComparisonReportTest.java (5), PolicyEvaluatorTest.java (5)
  control/RecommendationFlowTest.java (3, real processes)    cli/EvaluationCommandsTest.java (4)
samples/phase7-demo.txt;  .gitignore + cc-demo7/
<data dir>/reports/      reports written by the shell's 'recommend'
reports/                 default output folder of the offline 'compare' (not ignored by git:
                         Phase 8 experiment results may be kept)
```

## F. Build commands
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 clean package
```

## G. Test commands
```powershell
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=RecommendationEngineTest,ComparisonReportTest,PolicyEvaluatorTest"
powershell -ExecutionPolicy Bypass -File .\mvn-local.ps1 test "-Dtest=RecommendationFlowTest,EvaluationCommandsTest"
Get-Content samples\phase7-demo.txt | java -jar target\containercraft-0.1.0-SNAPSHOT.jar shell --data cc-demo7
java -jar target\containercraft-0.1.0-SNAPSHOT.jar report --dir cc-demo7\reports
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare --workloads 3 --instances 2 --duration 30m --startup 2s --scenario repeated-failure:target=svc-1-1,times=8,every=5s,at=2m --scenario random-crash:p=0.005,every=10s --failure random:mttf=10m --runs 10 --id exp1-a
java -jar target\containercraft-0.1.0-SNAPSHOT.jar recommend --report reports\exp1-a.json --current backoff:initial=1s,max=30s,attempts=5
java -jar target\containercraft-0.1.0-SNAPSHOT.jar compare-schedulers --report-dir reports
```

What the tests cover:
- **Recommendation (scores worked out by hand):**
  - min–max normalization gives 1.0 / 0.5 / 0.0;
  - a trade-off decided by the weights: balanced 0.7 against 0.6, `fewest-restarts` flips it, and
    0.3/0.7/0 gives 0.7;
  - a missing success rate is left out and the weights are rescaled (score 1 and 0.3/0.7); with only
    that metric weighted, no recommendation is made;
  - ties go to the current strategy, then to fewer restarts;
  - a current strategy that was not evaluated is reported;
  - the "nothing recovered" warning;
  - weight parsing and validation.
- **Reports:**
  - pooled MTTR (6.333 s of 3, 3, 13 s), median and success rate (0 of 2 when one recovery took
    longer than 5 min);
  - JSON round trip equal, including null values;
  - CSV quoting of strategies with commas, and empty cells for missing values;
  - per-run CSV;
  - files are never overwritten; `freeId`;
  - bad version, a scheduling report given as a comparison, invalid JSON, invalid id.
- **Evaluator:**
  - every strategy gets the same seeds, and duplicates are dropped;
  - a deterministic scenario runs once, with a note;
  - invalid input is rejected;
  - a chaos scenario worked out by hand: downtime 11 s, 3 failures, 2 wasted, recovery 23 s;
  - an incident scenario reproduces the replay: 5 failures, recovery 57 s, and 45 s for
    `always:delay=1s`.
- **Integration (real processes; passed 3 extra repeat runs):**
  - crash loop → `recommend` → report files equal to the report in memory → nothing changes before
    `approve`;
  - after `approve`: strategy changed, events in order MADE < STRATEGY_CHANGED (approved …) <
    APPROVED, current strategy from the log, the strategy survives a restart;
  - `reject`;
  - approve refused after a manual change;
  - `fewest-restarts` recommends the recorded backoff;
  - unknown workload, and a workload with no incident;
  - the whole flow through a shell script.
- **CLI:**
  - parsing and errors;
  - `compare` with `--runs 3` written twice gives equal results;
  - `recommend --report`;
  - `report` list and show (same text as `compare` printed);
  - `recommend --incident` on a saved simulation reads the current strategy from the log;
  - error messages; reports are never overwritten.

## H. Expected output

All output was produced on Windows on 2026-12-10 by the commands in G. It is copied, not edited;
cut where marked.

### Test run (`clean package`)
```
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.cli.EvaluationCommandsTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.control.RecommendationFlowTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.evaluation.ComparisonReportTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.evaluation.PolicyEvaluatorTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.containercraft.evaluation.RecommendationEngineTest
[INFO] Tests run: 266, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```
266 = 243 from Phases 1–6 + 23 new.

### Run 1 of `compare` equals the `chaos` command
The same scenario (1 workload × 2, 15 min, repeated failure + random crashes, `always:delay=1s`,
seed 42):
```
chaos:    svc-1                26s   97.11%        9        9       7      0    20.5s    20.5s  2/2 100%     0
compare:  check,always:delay=1s,42,900000,26000,0.9711,9,9,7,0,2,2,0,1.0000,9,3000 38000
```
Both show 26 s downtime, 9 failures, 9 restarts and 7 wasted restarts. The recoveries were 3 s and
38 s, whose mean is the 20.5 s MTTR.

### Experiment: three strategies, 10 runs each (`compare ... --runs 10 --id exp1-a`)
3 workloads × 2 instances, 30 min virtual, background failures `random:mttf=10m`, a repeated failure
of svc-1-1 (8 kills, every 5 s, from 2 min) and random crashes (p=0.005 every 10 s), seeds 42–51:
```
STRATEGY                                             DOWNTIME         (MIN-MAX)    AVAIL FAILURES RESTARTS  WASTED  LOOPS     MTTR   MEDIAN  SUCCESS
always:delay=1s                                         1m38s     (1m24s-1m48s)   98.18%     30.9     30.9     8.5    0.0     5.9s       3s     100%
backoff:initial=1s,max=30s,attempts=5                  28m51s    (28m37s-29m8s)   67.94%     24.9     23.9     6.1    1.0     4.4s       3s      95%
circuit-breaker:threshold=3,window=60s,cooldown=30s     4m29s      (4m7s-5m24s)   95.01%     30.5     30.5     8.4    6.3    13.2s       3s     100%
```
The same command run a second time (`--id exp1-b`) gave byte-identical summary and per-run CSV
files (`cmp`; the files differ only in the report id, which was replaced before comparing).

`recommend --report reports\exp1-a.json --current backoff:initial=1s,max=30s,attempts=5`:
```
STRATEGY                                             DOWNTIME  WASTED  SUCCESS    N.REC  N.EFF  N.SUC   SCORE
always:delay=1s                                         1m38s     8.5     100%     1.00   0.00   1.00   0.700  ##############
circuit-breaker:threshold=3,window=60s,cooldown=30s     4m29s     8.4     100%     0.90   0.04   1.00   0.671  #############
backoff:initial=1s,max=30s,attempts=5 *                28m51s     6.1      95%     0.00   1.00   0.00   0.300  ######

Recommended: always:delay=1s (score 0.700 of 1).
- Lowest mean downtime: 1m38s (next best: circuit-breaker:threshold=3,window=60s,cooldown=30s with 4m29s).
- Trade-off: its mean wasted restarts is 8.5; best is backoff:initial=1s,max=30s,attempts=5 with 6.1.
- Highest recovery success rate: 100% (tied with circuit-breaker:threshold=3,window=60s,cooldown=30s).
Compared with the current strategy backoff:initial=1s,max=30s,attempts=5 (score 0.300): mean downtime 28m51s -> 1m38s, mean wasted restarts 6.1 -> 8.5, recovery success rate 95% -> 100%.
Weak evidence: the top two scores differ by only 0.029; treat them as practically tied (more runs or other weights may change the order).
Based on 10 run(s) per strategy of report exp1-a (simulated). This is a weighted score of measured metrics, not machine learning.
```
The score of `circuit-breaker`, checked by hand from the mean downtimes in the CSV (ms):
- recovery: N = (1 731 504 − 269 517) / (1 731 504 − 98 528) = 0.895.
- efficiency: N = (8.5 − 8.4) / (8.5 − 6.1) = 0.042.
- success: N = 1.
- score: 0.4 × 0.895 + 0.3 × 0.042 + 0.3 × 1 = 0.671, as printed.

With `--weights fewest-restarts` the result flips to backoff (score 1.000), because it has the
fewest wasted restarts. It gives up instead of restarting.

What this one experiment shows (simulated; this scenario only):
- **backoff:** gives up on the instance hit by the repeated failure (LOOPS 1.0 in every run) and
  leaves it down for the rest of the 30 min. That causes almost all of its downtime.
- **always and circuit-breaker:** both recover every episode. The circuit breaker pauses about 6
  times per run, which costs about 3 extra minutes of downtime.
- **Weights:** which one is "best" depends on the weights; the tool reports that instead of hiding
  it.

### Scheduling report (`compare-schedulers --report-dir ...`, CSV)
```
report,scheduler,requested,placed,placement_success_rate,mean_cpu_utilization,mean_memory_utilization,load_imbalance,load_spread,avg_scheduling_micros
schedulers-4nodes-12req-seed42,round-robin,12,12,1.0000,0.7969,0.7266,0.2475,0.6250,10.208
schedulers-4nodes-12req-seed42,least-loaded,12,12,1.0000,0.7656,0.6797,0.0681,0.1875,15.158
schedulers-4nodes-12req-seed42,bin-packing,12,12,1.0000,0.8125,0.7500,0.3248,0.7500,23.425
```
The latency column is measured time and differs a little between runs; the other columns are
repeatable estimates.

### Real-mode demo (`samples/phase7-demo.txt`, cut)
```
cc> incidents
INC-001  pay          OPEN      CRASH_LOOP       crash (exit code 3)  2026-12-10T03:36:48.825Z     4        3     1      9.1s         -  backoff:initial=1s,max=8s,attempts=3
cc> recommend pay
evaluating strategies against the latest incident of pay (simulated replay) ...
report rec-pay-inc-001-20261210-033704  (incident, created 2026-12-10T03:37:04Z)
...
STRATEGY                                             DOWNTIME         (MIN-MAX)    AVAIL FAILURES RESTARTS  WASTED  LOOPS     MTTR   MEDIAN  SUCCESS
backoff:initial=1s,max=8s,attempts=3                     9.2s       (9.2s-9.2s)   42.80%      4.0      3.0     3.0    1.0        -        -       0%
always:delay=1s                                          5.2s       (5.2s-5.2s)   67.61%      5.0      5.0     4.0    0.0        -        -       0%
backoff:initial=1s,max=30s,attempts=5                    9.2s       (9.2s-9.2s)   42.80%      4.0      3.0     3.0    0.0        -        -       0%
circuit-breaker:threshold=3,window=60s,cooldown=30s     11.5s     (11.5s-11.5s)   28.53%      3.0      2.0     2.0    1.0        -        -       0%
...
Recommended: always:delay=1s (score 0.700 of 1).
- Lowest mean downtime: 5.2s (next best: backoff:initial=1s,max=8s,attempts=3 with 9.2s).
- Trade-off: its mean wasted restarts is 4.0; best is circuit-breaker:threshold=3,window=60s,cooldown=30s with 2.0.
- All strategies have the same recovery success rate (0%), so it does not decide.
Compared with the current strategy backoff:initial=1s,max=8s,attempts=3 (score 0.596): mean downtime 9.2s -> 5.2s, mean wasted restarts 3.0 -> 4.0, recovery success rate 0% -> 0%.
Warning: no strategy recovered in this evaluation (the fault did not end). A restart strategy cannot fix such a fault; the score only compares how much service each keeps meanwhile and at what restart cost. Fix the cause of the failures.
report files: cc-demo7\reports\rec-pay-inc-001-20261210-033704.json, ...csv, ...-runs.csv
Nothing has been changed. Type 'approve' to switch pay from backoff:initial=1s,max=8s,attempts=3 to always:delay=1s, or 'reject' to keep it.
cc> approve
approved: strategy of pay is now always:delay=1s (was backoff:initial=1s,max=8s,attempts=3; applies from the next failure)
cc> events pay --last 5
   16  2026-12-10T03:37:02.870Z  PROCESS_CRASHED     pay-1        RUNNING -> FAILED  (exit code 3 after 2364ms)
   17  2026-12-10T03:37:02.873Z  CRASH_LOOP_ENTERED  pay-1        FAILED -> CRASH_LOOP  (gave up after 3 restarts without a stable run; ...)
   18  2026-12-10T03:37:05.306Z  RECOMMENDATION_MADE pay           (waiting for approval)
   19  2026-12-10T03:37:05.364Z  STRATEGY_CHANGED    pay           (approved recommendation rec-pay-inc-001-20261210-033704)
   20  2026-12-10T03:37:05.367Z  RECOMMENDATION_APPROVED pay          backoff:initial=1s,max=8s,attempts=3 -> always:delay=1s  (approved by the user)
```
**A second shell session on the same data** restored `strategy=always:delay=1s`.
`report --dir cc-demo7\reports` listed the report, and no Python processes were left.

The recommendation is correct for these weights, and the warning matters: `flaky.py` crashes on
every start, so no strategy can recover it. `always` only keeps it up more often between crashes.

## I. Common errors and debugging
| Symptom | Cause / fix |
|---|---|
| `nothing to approve; run 'recommend <workload>' first` | No pending recommendation (it was approved, rejected, or recommended keeping the strategy). |
| `the strategy of X changed to ... after the recommendation` | The strategy was changed by hand; the recommendation is out of date. Run `recommend X` again. |
| `workload X has no recorded incident yet` | Recommendations are based on a recorded incident; wait for a failure (or use offline `compare` with chaos). |
| `no metric can be compared with weights ...` | The weighted metrics are missing for some strategy (usually the success rate when nothing was decided). Use other weights. |
| `Weak evidence: the top two scores differ by only ...` | The strategies are practically tied: more `--runs`, or decide with other weights. |
| `... already exists; reports are never overwritten` | Choose another `--id`, or leave `--id` out (a free name is chosen). |
| A report read back from its file was not equal to the original (bug found by the integration test) | Real-time durations carried nanoseconds; files store milliseconds. `RunMetrics` now keeps milliseconds. |
| `report` lists a file as `a scheduling report ...` | Scheduling reports are CSV/JSON tables of `compare-schedulers`, not strategy comparisons. |
| Edits by script broke `\n` in Java strings (development note) | Use the Edit tool for any text with backslashes (see the project memory note). |

## J. Completion checklist
- [x] PolicyEvaluator: identical conditions, same seeds, repeated runs; MTTR, downtime, restarts,
      wasted restarts, crash-loop frequency, recovery success rate
- [x] Scheduling metrics (utilization, imbalance, placement success, latency) as CSV/JSON
- [x] Comparison reports as JSON (readable back) and CSV (summary + per run), never overwritten,
      with the configuration recorded
- [x] RecommendationEngine: configurable weights and objectives, defined normalization, missing
      metrics handled, ties defined, explanation, weak-evidence and no-recovery warnings
- [x] User approval before any policy change; approve/reject recorded as events; refused when stale
- [x] Integration tests with real processes from crash to approved, persisted strategy
- [x] 23 new tests; full build 266/266 on Windows; demos and experiment run from the jar; repeatable
- [x] Status updated in CLAUDE.md and README.md

### Known limitations
- **Few metrics in the score:** it uses three of them, as the spec's formula does. MTTR is not in
  it, because it is missing whenever nothing recovers.
- **Restart efficiency:** this is measured by wasted restarts. A strategy that gives up early looks
  efficient, and its downtime is what balances that.
- **Incident recommendations:** these rest on one deterministic replay, so their evidence is only
  as good as the failure model (Phase 6 limitations).
- **Pending recommendation:** only one is held, in memory; it is lost when the shell exits. The
  `RECOMMENDATION_MADE` event stays in the log.
- **Charts:** none yet (Phase 8, from the CSV files).

### Thread-safety notes
- `PolicyEvaluator`, `RecommendationEngine` and the reports are stateless or immutable. Each run is
  single-threaded in its own simulation.
- `recommend` runs on the shell thread. It reads the log without holding a service lock, so
  supervision continues during the evaluation (about 0.1–4 s).
- The pending recommendation has its own lock, which is never held while other locks are taken (see
  C).
