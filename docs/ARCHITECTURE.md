# ContainerCraft: ResilienceLab — Architecture and UML

The diagrams below are written in Mermaid (rendered by GitHub and most Markdown viewers). Every
class, method and transition named here exists in the code under `src/main/java/com/containercraft/`.
The diagrams show the important types and relations, not every class.

## 1. Architecture (components and data flow)

```mermaid
flowchart TB
    user([User])
    subgraph CLI["cli: one JVM shell + offline one-shot commands"]
        shell["CLIApplication + CommandParser<br/>(Command records)"]
        offline["SimulationCli, IncidentCli,<br/>EvaluationCli, ChartCli"]
    end
    subgraph CONTROL["control: application services"]
        orch["OrchestrationService"]
        recon["ReconciliationEngine"]
    end
    subgraph CORE["supervision core (same code in real mode and simulation)"]
        pm["ProcessManager"]
        reg["ProcessRegistry<br/>Workload / ProcessInstance"]
        rec["RecoveryManager<br/>+ RestartStrategy"]
        health["HealthMonitor<br/>+ HealthChecker"]
        sm["StateMachine<br/>(LifecycleState + EnumMap table)"]
    end
    subgraph RUN["runner: WorkloadRunner"]
        os["OsProcessRunner<br/>(real OS processes)"]
        simr["SimulatedRunner<br/>(virtual processes on WorkerNodes)"]
    end
    subgraph SIM["simulation"]
        engine["SimulationEngine + VirtualClock<br/>(discrete events, single thread)"]
        cluster["Cluster + Scheduler<br/>(round-robin / least-loaded / bin-packing)"]
        chaos["ChaosInjector<br/>(6 scenarios)"]
    end
    subgraph EVENTS["events: source of truth"]
        bridge["LifecycleEventBridge"]
        pub["EventPublisher"]
        log[("events.jsonl<br/>EventLog: seq + CRC32")]
    end
    subgraph ANALYSIS["incident + evaluation"]
        inc["IncidentManager<br/>(projection)"]
        replay["IncidentReplayEngine<br/>(failure model)"]
        eval["PolicyEvaluator<br/>+ MetricsCollector"]
        recm["RecommendationEngine"]
        reports[("reports: JSON / CSV / SVG")]
    end
    store[("workloads.json<br/>process-records.json<br/>FileStateStore")]

    user --> shell
    user --> offline
    shell --> orch
    orch --> pm
    orch --> recon
    orch --> store
    recon --> pm
    pm --> reg
    pm --> sm
    pm -->|"WorkloadRunner"| os
    pm -->|"WorkloadRunner"| simr
    rec --> pm
    health --> pm
    simr --> cluster
    engine -.->|"TaskScheduler + TimeProvider"| rec
    chaos -->|"Simulation.kill"| pm
    pm -->|"InstanceListener"| bridge
    pm -->|"InstanceListener"| rec
    pm -->|"InstanceListener"| eval
    bridge --> pub --> log
    log --> inc --> replay --> engine
    eval --> reports
    replay --> eval --> recm
    recm -->|"approve: setStrategy"| orch
    offline --> log
    offline --> reports
```

**The three seams** make one supervision core serve both real processes and the simulation:

| Seam | Real mode | Simulation |
|---|---|---|
| `WorkloadRunner` | `OsProcessRunner` | `SimulatedRunner` |
| `TimeProvider` | system clock | `VirtualClock` |
| `TaskScheduler` | `RealTaskScheduler` (one control thread) | `SimulationEngine` (virtual time) |

## 2. UML class diagram — supervision core

```mermaid
classDiagram
    direction LR
    class OrchestrationService {
        -ProcessRegistry registry
        -ProcessManager processes
        -FileStateStore store
        -ReconciliationEngine reconciler
        -HealthMonitor health
        -MetricsCollector metrics
        -EventLog eventLog
        +deploy(WorkloadConfig) WorkloadView
        +stop(String) WorkloadView
        +start(String) WorkloadView
        +restart(String) WorkloadView
        +scale(String, int) WorkloadView
        +setStrategy(String, String, String) WorkloadView
        +recommend(String, String, List, Weights) RecommendationResult
        +approveRecommendation() String
        +restore(boolean) RestoreReport
    }
    class ProcessManager {
        -WorkloadRunner runner
        -TimeProvider time
        +launch(Workload, ProcessInstance, String) boolean
        +relaunch(Workload, ProcessInstance, long, String) boolean
        +stop(Workload, ProcessInstance, String) void
        +kill(ProcessInstance, String) boolean
        +addListener(InstanceListener) void
    }
    class ProcessRegistry {
        +register(Workload) void
        +get(String) Workload
        +all() List
    }
    class Workload {
        -ReentrantLock lock
        +config() WorkloadConfig
        +instances() List
    }
    class ProcessInstance {
        -StateMachine state
        -RestartStrategy strategy
        +transitionTo(LifecycleState, Instant, String) StateChange
        +history() List
    }
    class StateMachine {
        +transitionTo(LifecycleState, Instant, String) StateChange
        +isAllowed(LifecycleState, LifecycleState)$ boolean
    }
    class LifecycleState {
        <<enumeration>>
        PENDING
        STARTING
        RUNNING
        UNHEALTHY
        FAILED
        EXITED
        BACKOFF
        RESTARTING
        CRASH_LOOP
        STOPPING
        STOPPED
    }
    class WorkloadConfig {
        +builder(String) Builder
        +restartStrategy() String
        +desiredInstances() int
    }
    class WorkloadRunner {
        <<interface>>
        +start(WorkloadConfig, String) RunHandle
    }
    class RunHandle {
        <<interface>>
        +onExit() CompletableFuture
        +stop(Duration) ExitInfo
    }
    class OsProcessRunner
    class SimulatedRunner
    class RestartStrategy {
        <<interface>>
        +decide(ExitInfo, Instant) RestartDecision
    }
    class AlwaysRestart
    class OnFailureRestart
    class ExponentialBackoff
    class CircuitBreaker
    class StrategyFactory {
        +create(String) RestartStrategy
    }
    class RecoveryManager {
        -TaskScheduler scheduler
    }
    class InstanceListener {
        <<interface>>
        +onStateChanged(ProcessInstance, StateChange) void
    }
    class HealthChecker {
        <<interface>>
        +isHealthy(RunHandle, HealthCheckConfig) boolean
    }
    class AliveHealthChecker
    class TcpHealthChecker
    class ReconciliationEngine
    class StateStore {
        <<interface>>
        +loadWorkloads() WorkloadsFile
    }
    class FileStateStore
    class Scheduler {
        <<interface>>
        +select(List, ResourceConfig) Optional
    }
    class RoundRobinScheduler
    class LeastLoadedScheduler
    class BinPackingScheduler

    OrchestrationService *-- ProcessManager
    OrchestrationService *-- ProcessRegistry
    OrchestrationService *-- ReconciliationEngine
    OrchestrationService --> FileStateStore
    ProcessRegistry o-- Workload
    Workload o-- ProcessInstance
    Workload --> WorkloadConfig
    ProcessInstance *-- StateMachine
    StateMachine --> LifecycleState
    ProcessInstance --> RestartStrategy
    ProcessManager --> WorkloadRunner
    ProcessManager --> InstanceListener : notifies
    WorkloadRunner ..> RunHandle : creates
    WorkloadRunner <|.. OsProcessRunner
    WorkloadRunner <|.. SimulatedRunner
    RestartStrategy <|.. AlwaysRestart
    RestartStrategy <|.. OnFailureRestart
    RestartStrategy <|.. ExponentialBackoff
    RestartStrategy <|.. CircuitBreaker
    StrategyFactory ..> RestartStrategy : creates
    InstanceListener <|.. RecoveryManager
    RecoveryManager --> ProcessManager
    RecoveryManager ..> StrategyFactory
    ReconciliationEngine --> ProcessRegistry
    ReconciliationEngine --> ProcessManager
    HealthChecker <|.. AliveHealthChecker
    HealthChecker <|.. TcpHealthChecker
    StateStore <|.. FileStateStore
    Scheduler <|.. RoundRobinScheduler
    Scheduler <|.. LeastLoadedScheduler
    Scheduler <|.. BinPackingScheduler
```

## 3. UML class diagram — events, incidents, evaluation

```mermaid
classDiagram
    direction LR
    class InstanceListener {
        <<interface>>
    }
    class LifecycleEventBridge {
        +onStateChanged(ProcessInstance, StateChange) void
    }
    class MetricsCollector {
        +workload(String, int) WorkloadMetrics
    }
    class EventListener {
        <<interface>>
        +onEvent(DomainEvent) void
    }
    class EventPublisher {
        +subscribe(EventListener) void
        +publish(DomainEvent) void
    }
    class EventRecorder
    class InMemoryEventStore
    class EventLog {
        +append(DomainEvent) long
        +recover() Recovery
        +read(Path) List
    }
    class DomainEvent {
        <<record>>
        id
        type
        at
        workload
        instanceId
        experiment
        data
    }
    class IncidentManager {
        +incidents(List, Instant) List
    }
    class Incident {
        <<record>>
    }
    class IncidentReplayEngine {
        +model(Incident, Duration) ReplayModel
        +replay(Incident, ReplayModel, String, int[], boolean) Result
    }
    class EvaluationScenario {
        <<interface>>
        +run(String, long) RunMetrics
        +deterministic() boolean
    }
    class ChaosScenario
    class IncidentScenario
    class PolicyEvaluator {
        +evaluate(EvaluationScenario, List, int, long, String, Instant) ComparisonReport
    }
    class ComparisonReport {
        <<record>>
        +toJson() String
        +toCsv() String
        +read(Path) ComparisonReport
    }
    class StrategyResult {
        <<record>>
    }
    class RunMetrics {
        <<record>>
    }
    class RecommendationEngine {
        +recommend(ComparisonReport, Weights, String) Recommendation
    }
    class Weights {
        <<record>>
    }
    class Simulation
    class ChaosInjector

    InstanceListener <|.. LifecycleEventBridge
    InstanceListener <|.. MetricsCollector
    LifecycleEventBridge --> EventPublisher
    EventPublisher o-- EventListener
    EventListener <|.. EventRecorder
    EventListener <|.. InMemoryEventStore
    EventRecorder --> EventLog
    EventPublisher ..> DomainEvent
    IncidentManager ..> DomainEvent : reads
    IncidentManager ..> Incident : computes
    IncidentReplayEngine --> IncidentManager
    IncidentReplayEngine ..> Simulation : fresh per strategy
    EvaluationScenario <|.. ChaosScenario
    EvaluationScenario <|.. IncidentScenario
    ChaosScenario ..> ChaosInjector
    ChaosScenario ..> Simulation
    IncidentScenario --> IncidentReplayEngine
    PolicyEvaluator ..> EvaluationScenario
    PolicyEvaluator ..> ComparisonReport : creates
    ComparisonReport *-- StrategyResult
    StrategyResult *-- RunMetrics
    RecommendationEngine ..> ComparisonReport
    RecommendationEngine --> Weights
```

## 4. Process lifecycle (State pattern, as an enum + transition table)

Exactly the table in `lifecycle/StateMachine.java`; any other transition throws
`IllegalTransitionException`.

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> STARTING
    PENDING --> STOPPED
    STARTING --> RUNNING
    STARTING --> FAILED
    STARTING --> EXITED
    STARTING --> STOPPING
    RUNNING --> UNHEALTHY
    RUNNING --> FAILED
    RUNNING --> EXITED
    RUNNING --> STOPPING
    UNHEALTHY --> RUNNING
    UNHEALTHY --> FAILED
    UNHEALTHY --> EXITED
    UNHEALTHY --> STOPPING
    FAILED --> BACKOFF
    FAILED --> CRASH_LOOP
    FAILED --> STARTING
    FAILED --> STOPPED
    EXITED --> BACKOFF
    EXITED --> CRASH_LOOP
    EXITED --> STARTING
    EXITED --> STOPPED
    BACKOFF --> RESTARTING
    BACKOFF --> STOPPED
    RESTARTING --> RUNNING
    RESTARTING --> FAILED
    RESTARTING --> EXITED
    RESTARTING --> STOPPING
    CRASH_LOOP --> RESTARTING
    CRASH_LOOP --> STARTING
    CRASH_LOOP --> STOPPED
    STOPPING --> STOPPED
    STOPPED --> STARTING
```
STOPPED has no edge to BACKOFF or RESTARTING: the table itself guarantees that a manually stopped
workload is never restarted automatically.

## 5. Sequence diagrams

### 5.1 A real process crashes and is restarted

```mermaid
sequenceDiagram
    participant P as OS process
    participant H as OsRunHandle
    participant PM as ProcessManager
    participant I as ProcessInstance
    participant RM as RecoveryManager
    participant S as RestartStrategy
    participant T as TaskScheduler (control thread)
    participant B as LifecycleEventBridge
    participant L as EventLog

    P-->>H: exits with code 3
    H-->>PM: onExit() completes (ExitInfo, stopRequested = false)
    PM->>I: transitionTo(FAILED) under synchronized(instance)
    PM-->>RM: onStateChanged (outside the lock)
    PM-->>B: onStateChanged
    B->>L: append PROCESS_CRASHED (seq, CRC32)
    RM->>S: decide(exit, now)
    S-->>RM: RestartDecision RESTART after 1 s
    RM->>I: transitionTo(BACKOFF)
    RM->>T: schedule(1 s, relaunch)
    T->>PM: relaunch(workload, instance, generation)
    PM->>I: check generation and state, transitionTo(RESTARTING)
    PM->>H: WorkloadRunner.start(config, id) -> new handle
    PM->>I: transitionTo(RUNNING)
    B->>L: append RESTART_REQUESTED, RESTART_STARTED, RESTART_COMPLETED
```

### 5.2 Chaos experiment, incident, replay, recommendation, approval

```mermaid
sequenceDiagram
    actor U as User
    participant C as CLIApplication
    participant O as OrchestrationService
    participant IM as IncidentManager
    participant E as PolicyEvaluator
    participant IS as IncidentScenario
    participant R as IncidentReplayEngine
    participant RE as RecommendationEngine

    U->>C: recommend pay
    C->>O: recommend("pay", null, [], BALANCED)
    O->>IM: incidents(events from events.jsonl, now)
    IM-->>O: INC-001 (CRASH_LOOP)
    O->>E: evaluate(IncidentScenario, strategies, 1, 42, id, now)
    loop each strategy
        E->>IS: run(strategy, seed)
        IS->>R: replay(incident, model, strategy)
        R-->>IS: replayed incidents + metrics (fresh Simulation)
    end
    E-->>O: ComparisonReport (written to reports/)
    O->>RE: recommend(report, weights, current)
    RE-->>O: Recommendation + explanation
    O-->>C: pending (nothing changed), RECOMMENDATION_MADE logged
    C-->>U: table, reasons, "type approve"
    U->>C: approve
    C->>O: approveRecommendation()
    O->>O: setStrategy(pay, always, "approved recommendation ...")
    O-->>U: STRATEGY_CHANGED and RECOMMENDATION_APPROVED logged
```

### 5.3 Deploy

```mermaid
sequenceDiagram
    actor U as User
    participant C as CommandParser / CLIApplication
    participant O as OrchestrationService
    participant W as Workload
    participant FS as FileStateStore
    participant PM as ProcessManager
    participant R as WorkloadRunner

    U->>C: deploy web --instances 2 --strategy always -- python app.py
    C->>C: parse into Command.Deploy(WorkloadConfig via Builder)
    C->>O: deploy(config)
    O->>W: new Workload(config), lock()
    O->>FS: saveWorkloads (survives a crash from here on)
    O-->>O: publish WORKLOAD_CREATED
    loop desiredInstances
        O->>PM: launch(workload, createInstance)
        PM->>R: start(config, instanceId)
        R-->>PM: RunHandle (PID + start time saved as ProcessIdentity)
    end
    O->>W: unlock()
    O-->>C: WorkloadView
```

## 6. Threads

| Thread | Does | Protects shared state by |
|---|---|---|
| shell thread | user commands | `Workload.lock()` for add/start/remove; instance changes inside `synchronized (instance)` |
| control thread (`RealTaskScheduler`, one thread) | scheduled restarts, health checks, reconciliation | re-checks instance generation and state under the lock; the reconciler only `tryLock()`s |
| process exit threads (`CompletableFuture` callbacks) | turn an exit into FAILED/EXITED | the stop flag is set before signalling; a requested stop is never a failure |
| shutdown hook | stops all child processes | idempotent `close()` |
| simulation | everything, on one thread in virtual time | the engine refuses calls from other threads |

Listeners are never called while an instance lock is held. `EventPublisher.publish` is synchronized,
so the log order (`seq`) is one global order.
