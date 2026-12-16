# ContainerCraft: ResilienceLab — Original Project Specification

_Verbatim copy of the specification provided by the student. Source of truth for requirements._

# PROJECT MASTER SPECIFICATION

# ContainerCraft: ResilienceLab
## A Java-Based Self-Healing Process Orchestrator with Chaos Testing and Incident Replay

---

# 1. ROLE OF THE AI

Act as a senior Java software architect, backend systems engineer, distributed systems engineer, and technical mentor.

Your responsibility is to help me design, implement, test, debug, and complete a production-quality academic prototype called ContainerCraft: ResilienceLab.

Do not treat this as a simple Java CRUD application.

This is a systems engineering project involving:
- Operating-system process management.
- Process lifecycle management.
- Concurrency and multithreading.
- Object-oriented architecture.
- Design patterns.
- Failure detection.
- Automatic recovery.
- Workload scheduling.
- Simulation.
- Chaos engineering.
- Event sourcing.
- Incident replay.
- Experimental performance evaluation.

You must guide development incrementally. Explain architectural decisions, generate complete Java files, identify dependencies between modules, and validate implementations before proceeding.

Do not generate the entire application in one response. Build it phase by phase.

# 2. PROJECT OVERVIEW

ContainerCraft is a Java-based process orchestration and resilience-testing platform.

Its purpose is to manage applications running on a computer, detect failures, automatically recover failed applications, deliberately inject failures for testing, and evaluate which recovery strategy performs best.

The project combines three major capabilities:

1. Process orchestration.
2. Chaos engineering and failure simulation.
3. Incident replay and recovery-policy evaluation.

The central idea is to create a system that does not merely restart failed applications.

It should also understand how applications fail, record failure events, reproduce failure scenarios in simulation, compare different recovery strategies, and recommend a better recovery policy.

# 3. PROBLEM STATEMENT

In normal application deployment, developers often manage multiple applications, background workers, backend services, and scheduled processes.

Applications can:
- Crash unexpectedly.
- Fail during startup.
- Become unhealthy.
- Consume excessive resources.
- Enter repeated restart loops.
- Stop responding.
- Experience repeated failures.

Existing process-management and orchestration tools provide different mechanisms for managing these failures.

However, this project focuses on independently implementing the internal mechanisms of process supervision and experimentally evaluating alternative recovery strategies.

The main problem is:

How can we build a Java-based system that manages real operating-system processes, detects failures, recovers applications automatically, and experimentally determines which recovery strategy performs best under different failure conditions?

# 4. MAIN OBJECTIVES

The system must:

1. Launch actual operating-system processes.
2. Track process IDs and lifecycle states.
3. Capture application logs.
4. Monitor process execution.
5. Detect process failures.
6. Automatically recover failed applications.
7. Support interchangeable recovery strategies.
8. Maintain a desired number of application instances.
9. Simulate workloads and worker nodes.
10. Inject controlled failures.
11. Record application lifecycle and failure events.
12. Replay recorded failure scenarios in simulation.
13. Compare recovery strategies using measurable metrics.
14. Generate reports and recommend suitable recovery strategies.

# 5. HOW THE PROJECT DIFFERS FROM EXISTING TOOLS

The project is inspired by:

PM2:
- Process launching.
- Process supervision.
- Logs.
- Restart policies.

Docker:
- Pluggable execution runtime.
- Application configuration.
- Separation between application configuration and execution mechanism.

Kubernetes:
- Desired-state management.
- Reconciliation.
- Health checks.
- Workload scheduling concepts.

ContainerCraft does not aim to replace these tools.

It independently implements simplified process orchestration and resilience mechanisms using Java.

Its distinctive feature is the combination of:
- Controlled failure injection.
- Immutable incident recording.
- Failure-scenario replay.
- What-if recovery-policy comparison.
- Quantitative resilience evaluation.

Do not claim that no existing software offers similar capabilities.

# 6. HIGH-LEVEL SYSTEM ARCHITECTURE

The application should contain the following major modules.

## Module A: Process Orchestration Engine

Responsible for managing actual applications.

Responsibilities:
- Accept application configurations.
- Launch applications.
- Stop applications.
- Restart applications.
- Track process IDs.
- Maintain lifecycle states.
- Capture standard output and error.
- Detect unexpected process termination.
- Maintain the desired number of instances.

Technologies:
- Java ProcessBuilder.
- Java ProcessHandle.
- ExecutorService.
- ScheduledExecutorService.
- ConcurrentHashMap.
- Java NIO.

## Module B: Runtime Abstraction

Create a common interface named WorkloadRunner.

It must separate workload management logic from the underlying execution mechanism.

Implement two runners.

### 1. OsProcessRunner

This implementation launches real operating-system processes.

Use:
- ProcessBuilder to start processes.
- Process to control launched processes.
- ProcessHandle to inspect processes.
- ProcessHandle.Info to inspect process information.

Responsibilities:
- Start actual executables.
- Capture process output.
- Obtain PID.
- Detect termination.
- Terminate processes.
- Report process status.

The system must be capable of running Java programs, Python scripts, and compiled C/C++ executables, subject to the host machine's installed runtimes.

### 2. SimulatedRunner

This implementation simulates workloads without launching separate operating-system processes.

It should simulate:
- Application startup time.
- Application runtime.
- Application failure.
- Restart behaviour.
- CPU usage estimates.
- Memory usage estimates.
- Node capacity.
- Resource consumption.

Use deterministic random seeds for repeatable experiments.

The simulation should support large numbers of lightweight virtual workloads without requiring one operating-system process or one dedicated thread for every workload.

Important: The simulated runner and real process runner must implement the same high-level interface, but simulation must not be presented as actual OS resource measurement.

# 7. MODULE C: PROCESS LIFECYCLE STATE MACHINE

Create a state-management system.

Suggested states:

- PENDING
- STARTING
- RUNNING
- UNHEALTHY
- FAILED
- BACKOFF
- RESTARTING
- CRASH_LOOP
- STOPPING
- STOPPED

Define valid transitions between states.

Example:

PENDING → STARTING → RUNNING

RUNNING → FAILED

FAILED → BACKOFF

BACKOFF → RESTARTING

RESTARTING → RUNNING

Repeated failures may transition into CRASH_LOOP.

A manually stopped process must not be restarted automatically.

Use the State design pattern where it improves the design. Do not create unnecessary classes simply to demonstrate a pattern.

The lifecycle state machine must be testable independently.

# 8. MODULE D: RECOVERY STRATEGIES

Create an interface:

RestartStrategy

Implement the following strategies.

## 1. AlwaysRestart

Restart the application whenever it unexpectedly terminates.

## 2. OnFailureRestart

Restart only when the process exits with a failure status.

## 3. ExponentialBackoff

Increase the delay between repeated restart attempts.

Example:

Attempt 1: 1 second
Attempt 2: 2 seconds
Attempt 3: 4 seconds
Attempt 4: 8 seconds

Include:
- Maximum delay.
- Maximum restart attempts.
- Configurable initial delay.
- Reset rules after stable execution.

## 4. CircuitBreaker

Prevent continuous restart attempts when an application repeatedly fails.

Suggested states:

CLOSED:
Normal operation.

OPEN:
Recovery attempts temporarily blocked.

HALF_OPEN:
Allow a controlled recovery attempt to determine whether the application has recovered.

Use configurable thresholds and cooldown durations.

All strategies must implement the same interface so the recovery engine can switch between them.

# 9. MODULE E: RECONCILIATION ENGINE

Implement a reconciliation engine inspired by Kubernetes' desired-state architecture.

The user defines a desired configuration.

Example:

Application: PaymentService
Desired instances: 3
Restart strategy: ExponentialBackoff

The engine continuously compares:

Desired state versus actual state.

Example:

Desired instances = 3
Running instances = 2

The engine identifies the mismatch and requests one additional instance.

Responsibilities:
- Compare desired and actual state.
- Detect missing instances.
- Detect unhealthy instances.
- Request recovery.
- Maintain the desired replica count.
- Respect manual stop and deletion requests.
- Avoid duplicate recovery actions.
- Prevent concurrent reconciliation races.

Implement reconciliation at a configurable interval using ScheduledExecutorService.

# 10. MODULE F: SIMULATED WORKLOAD AND NODE SCHEDULING

Create a simulated environment with approximately 3–5 worker nodes.

These are logical nodes inside the Java application, not separate physical machines.

Each node should contain:
- Node ID.
- CPU capacity.
- Memory capacity.
- Current estimated CPU usage.
- Current estimated memory usage.
- Assigned workloads.
- Node health status.

Create a Scheduler interface.

Implement:

## 1. RoundRobinScheduler

Distribute workloads sequentially across available nodes.

## 2. LeastLoadedScheduler

Choose the eligible node with the lowest current load.

## 3. BinPackingScheduler

Attempt to place workloads efficiently while respecting simulated resource capacity.

The scheduler should consider:
- Requested CPU.
- Requested memory.
- Available CPU.
- Available memory.
- Node health.

Reject or report workloads that cannot be placed.

Compare scheduling algorithms using:
- Node utilization.
- Load imbalance.
- Placement success rate.
- Scheduling time.

Do not claim that simulated resource usage represents actual hardware resource consumption.

# 11. MODULE G: CHAOS INJECTION ENGINE

Create a class named ChaosInjector.

Its purpose is to introduce controlled failures into the system.

Support the following failure scenarios.

## 1. ProcessCrash

Terminate a selected real process or simulate a workload failure.

## 2. RandomCrash

Randomly select eligible simulated workloads and fail them.

## 3. StartupDelay

Increase the time required for a workload to become ready.

## 4. ResourceSpike

Simulate a sudden increase in CPU or memory consumption.

## 5. NodeOverload

Make a simulated node exceed its configured capacity.

## 6. RepeatedFailure

Fail the same workload multiple times to test restart strategies and crash-loop detection.

Chaos experiments must be configurable.

Include:
- Failure type.
- Target workload.
- Failure probability where relevant.
- Experiment duration.
- Random seed.
- Failure timestamp.

Safety requirements:
- Never kill arbitrary operating-system processes.
- Real-process chaos injection must target only processes launched and registered by ContainerCraft.
- Require explicit user confirmation for destructive experiments.
- Prefer simulation for large-scale chaos experiments.

# 12. MODULE H: EVENT SYSTEM AND EVENT SOURCING

Create an event-driven architecture.

Every important action should generate an event.

Examples:

- WorkloadCreatedEvent.
- ProcessStartedEvent.
- ProcessStoppedEvent.
- ProcessCrashedEvent.
- HealthCheckFailedEvent.
- RestartRequestedEvent.
- RestartCompletedEvent.
- NodeOverloadedEvent.
- ResourceSpikeEvent.
- WorkloadRecoveredEvent.

Each event should contain:
- Unique event ID.
- Event type.
- Workload ID.
- Timestamp.
- Relevant event data.
- Incident or experiment ID when applicable.

Events should be immutable.

Implement an EventPublisher and EventListener or equivalent observer mechanism.

Listeners should include:
- EventRecorder.
- MetricsCollector.
- Dashboard event subscriber.
- Logging component.

Persist events using an append-only file-based event log.

Important:
Distinguish between event sourcing and merely writing logs.

The event log should contain enough structured information to reconstruct relevant application lifecycle and incident state.

Define how events are ordered, serialized, versioned, and recovered after an interrupted write.

# 13. MODULE I: INCIDENT RECORDING

An incident represents a failure or sequence of related failures affecting a workload.

An incident should include:

- Incident ID.
- Workload ID.
- Start time.
- End time.
- Failure cause.
- Failure events.
- Recovery events.
- Applied restart strategy.
- Number of restart attempts.
- Total downtime.
- Recovery duration.
- Associated experiment ID.

The system must group related events into incidents.

A single crash and a repeated crash loop should be distinguishable.

# 14. MODULE J: INCIDENT REPLAY ENGINE

This is one of the headline features.

Create an IncidentReplayEngine.

Its purpose is to reproduce a recorded failure scenario in the simulated environment.

The engine must:

1. Load a recorded incident.
2. Retrieve its relevant external failure conditions.
3. Recreate the workload's initial state.
4. Reproduce the recorded failure timing or failure conditions.
5. Execute the simulation using the original recovery strategy.
6. Execute the same scenario using alternative recovery strategies.
7. Collect results.
8. Generate a comparison report.

Important distinction:

Do not replay old restart decisions as fixed events when testing an alternative policy.

Replay the external failure conditions and allow each strategy to independently generate its own recovery decisions.

For example:

Original scenario:
PaymentService crashes repeatedly.

Test A:
AlwaysRestart.

Test B:
ExponentialBackoff.

Test C:
CircuitBreaker.

Compare their results.

The simulator must model failure conditions consistently across strategies.

The same random seed and scenario parameters should be used when comparing policies.

# 15. MODULE K: WHAT-IF POLICY EVALUATION

Create a PolicyEvaluator.

It should compare recovery strategies under identical simulated conditions.

Calculate:

## Mean Time to Recovery (MTTR)

Average duration required to restore service after a failure, using a clearly documented definition.

## Total Downtime

Total time during which the service is unavailable.

## Restart Count

Number of restart attempts.

## Wasted Restarts

Restart attempts that do not result in a stable or healthy service.

Define this metric precisely before implementation.

## Crash Loop Frequency

Number of times the workload enters the crash-loop state.

## Recovery Success Rate

Percentage of incidents successfully recovered within the configured recovery window.

## Scheduling Metrics

- Node utilization.
- Load imbalance.
- Placement success rate.
- Scheduling latency.

Generate structured comparison reports in CSV or JSON.

Provide charts where useful.

Do not fabricate experimental values.

# 16. MODULE L: RECOMMENDATION ENGINE

Create a RecommendationEngine.

It should analyze comparison reports and recommend a recovery strategy based on measurable objectives.

For example:

- Lowest downtime.
- Fewest restart attempts.
- Highest recovery success rate.
- Best balance between downtime and restart overhead.

Use configurable evaluation weights.

Example:

Score =
(Weight1 × Normalized recovery performance)
+
(Weight2 × Normalized restart efficiency)
+
(Weight3 × Normalized recovery success)

Define normalization and handle missing or incomparable metrics correctly.

The recommendation engine must explain why it selected a particular strategy.

Automatic policy application is optional.

For the initial implementation, require user approval before changing a workload's active recovery policy.

Do not claim that the system is machine learning-based. It is a metrics-driven recommendation mechanism unless a genuine learning model is implemented.

# 17. MODULE M: COMMAND-LINE INTERFACE

A CLI is mandatory.

Suggested commands:

containercraft deploy
containercraft list
containercraft status
containercraft stop
containercraft restart
containercraft logs
containercraft chaos run
containercraft incidents
containercraft incident replay
containercraft compare
containercraft recommend
containercraft report

Example:

containercraft deploy payment-service

containercraft list

containercraft status payment-service

containercraft chaos run --scenario repeated-failure

containercraft incident replay --id INC-001

containercraft compare --incident INC-001

containercraft recommend --incident INC-001

The exact syntax may be refined during implementation.

CLI operations must call application services rather than directly modifying internal data structures.

# 18. MODULE N: JAVA FX DASHBOARD (OPTIONAL)

Build a JavaFX dashboard after the core system is stable.

Suggested screens:

## Dashboard
- Number of active workloads.
- Running instances.
- Failed instances.
- Active incidents.
- Current experiments.

## Workload Management
- Workload name.
- PID.
- Status.
- Restart strategy.
- Start/stop/restart actions.

## Node Monitoring
- Simulated worker nodes.
- Estimated CPU usage.
- Estimated memory usage.
- Workload distribution.

## Chaos Testing
- Select failure scenario.
- Select workload.
- Configure experiment.
- Start and stop experiments.

## Incident Timeline
- Chronological failure events.
- Restart attempts.
- Recovery actions.
- Total downtime.

## Policy Comparison
- Compare AlwaysRestart.
- Compare ExponentialBackoff.
- Compare CircuitBreaker.
- Display metrics and charts.

Use JavaFX controls and Java-based UI code.

Do not introduce a separate Node.js or React backend.

The dashboard is not more important than the core engine.

# 19. OBJECT-ORIENTED PROGRAMMING REQUIREMENTS

The project must demonstrate OOP naturally.

Encapsulation:
- Keep workload and process state private.
- Expose controlled operations.

Abstraction:
- WorkloadRunner.
- RestartStrategy.
- Scheduler.
- StateStore.
- HealthChecker.

Inheritance:
- Use only where a genuine is-a relationship exists.
- Do not force inheritance simply to demonstrate it.

Polymorphism:
- Switch between real and simulated runners.
- Switch between scheduling strategies.
- Switch between recovery strategies.

Composition:
- OrchestrationService uses ProcessManager.
- RecoveryManager uses RestartStrategy.
- ReconciliationEngine uses workload registry and process manager.

Concurrency:
- Use appropriate executors.
- Avoid blocking the JavaFX UI thread.
- Protect shared state.
- Handle concurrent events and shutdown correctly.

# 20. DESIGN PATTERNS

Use the following patterns where appropriate.

Strategy:
- Restart strategies.
- Scheduling algorithms.

State:
- Process lifecycle.

Observer:
- Event notification.

Command:
- Deploy, stop, restart and scale actions.

Factory:
- Create runners and strategies from configuration.

Repository:
- Persist workloads, process records and incidents.

Builder:
- Construct workload configurations.

Memento:
- Optional snapshots for simulation state restoration.

Event sourcing:
- Append-only event history used to reconstruct relevant state.

Do not over-engineer the application or add patterns without a practical reason.

# 21. TECHNICAL STACK

Required:
- Java 21.
- Maven.
- Java NIO.
- ProcessBuilder.
- ProcessHandle.
- ExecutorService.
- ScheduledExecutorService.
- ConcurrentHashMap.
- JUnit 5.

Optional:
- JavaFX 21.
- Jackson for JSON serialization.
- SLF4J with a logging implementation.
- Java charting library if necessary.

Persistence:
- File-based storage initially.
- Append-only structured event log.
- JSON or another clearly defined serialization format.
- Separate files or directories for workload metadata, process records, incidents and experiment reports.

Do not require:
- Spring Boot.
- MongoDB.
- MySQL.
- Redis.
- Kubernetes.
- Docker.
- A separate Python backend.
- A separate Node.js backend.

The core application must remain Java.

# 22. SUGGESTED PACKAGE STRUCTURE

Use a modular Maven structure.

com.containercraft
|
|-- ContainerCraft.java
|
|-- cli/
|   |-- CommandParser.java
|   |-- CLIApplication.java
|
|-- config/
|   |-- WorkloadConfig.java
|   |-- ResourceConfig.java
|
|-- model/
|   |-- Workload.java
|   |-- ProcessInstance.java
|   |-- WorkerNode.java
|   |-- Incident.java
|   |-- Experiment.java
|
|-- runner/
|   |-- WorkloadRunner.java
|   |-- OsProcessRunner.java
|   |-- SimulatedRunner.java
|
|-- process/
|   |-- ProcessManager.java
|   |-- ProcessRegistry.java
|
|-- lifecycle/
|   |-- LifecycleState.java
|   |-- StateMachine.java
|
|-- recovery/
|   |-- RestartStrategy.java
|   |-- AlwaysRestart.java
|   |-- OnFailureRestart.java
|   |-- ExponentialBackoff.java
|   |-- CircuitBreaker.java
|   |-- RecoveryManager.java
|
|-- control/
|   |-- ReconciliationEngine.java
|   |-- DeploymentController.java
|
|-- scheduler/
|   |-- Scheduler.java
|   |-- RoundRobinScheduler.java
|   |-- LeastLoadedScheduler.java
|   |-- BinPackingScheduler.java
|
|-- simulation/
|   |-- SimulationEngine.java
|   |-- SimulatedWorkload.java
|   |-- SimulatedNode.java
|
|-- chaos/
|   |-- ChaosInjector.java
|   |-- FailureScenario.java
|
|-- events/
|   |-- DomainEvent.java
|   |-- EventPublisher.java
|   |-- EventListener.java
|   |-- EventRecorder.java
|
|-- incident/
|   |-- IncidentManager.java
|   |-- IncidentReplayEngine.java
|
|-- evaluation/
|   |-- PolicyEvaluator.java
|   |-- MetricsCollector.java
|   |-- RecommendationEngine.java
|   |-- ComparisonReport.java
|
|-- persistence/
|   |-- StateStore.java
|   |-- FileStateStore.java
|
|-- ui/
|   |-- ContainerCraftApp.java
|
|-- util/
    |-- TimeProvider.java
    |-- IdGenerator.java

You may refine the package structure if needed, but preserve clear separation of responsibilities.

# 23. DATA FLOW

The main workflow should be:

1. User submits workload configuration.
2. Configuration is validated.
3. Deployment controller registers the workload.
4. Reconciliation engine checks desired state.
5. Scheduler selects an eligible execution target.
6. WorkloadRunner launches the workload.
7. ProcessManager tracks execution.
8. EventPublisher emits lifecycle events.
9. EventRecorder persists events.
10. MetricsCollector calculates performance metrics.
11. A failure occurs.
12. RecoveryManager selects the configured RestartStrategy.
13. The process is restarted or marked for further recovery.
14. ChaosInjector can introduce additional controlled failures.
15. IncidentManager groups relevant events.
16. IncidentReplayEngine reproduces the failure scenario in simulation.
17. PolicyEvaluator compares alternative strategies.
18. RecommendationEngine suggests a policy.
19. User approves or rejects the recommendation.

# 24. TESTING AND VALIDATION

Create automated tests for each major module.

Required tests:

Process management:
- Start a test process.
- Check PID.
- Check process status.
- Stop the process.
- Verify logs.

Lifecycle:
- Validate legal transitions.
- Reject illegal transitions.
- Verify manual stop behaviour.

Recovery:
- Test all restart strategies.
- Verify exponential backoff.
- Verify circuit breaker transitions.

Reconciliation:
- Desired instances = 3.
- Actual instances = 2.
- Verify that the system requests one replacement.

Simulation:
- Verify deterministic behaviour using the same seed.
- Verify different failure scenarios.

Chaos:
- Verify crash injection.
- Verify repeated failure handling.

Event system:
- Verify event ordering and persistence.
- Verify recovery from incomplete log writes where applicable.

Replay:
- Replay an incident using its original policy.
- Compare replay behaviour with the original incident.
- Replay under alternative policies.

Evaluation:
- Verify metric calculations using known test cases.
- Verify comparison reports.

# 25. EXPERIMENTAL EVALUATION

The project must produce measurable results.

Prepare controlled experiments comparing:

AlwaysRestart
ExponentialBackoff
CircuitBreaker

Use identical failure scenarios for each policy.

Run multiple repetitions and report:
- Average downtime.
- Median recovery time.
- Restart attempts.
- Wasted restarts.
- Recovery success rate.
- Crash-loop frequency.

For scheduling experiments compare:
- RoundRobin.
- LeastLoaded.
- BinPacking.

Measure:
- Node utilization.
- Load imbalance.
- Scheduling latency.
- Placement success rate.

Use reproducible seeds and record configuration details.

Do not generate fake results. All tables and charts must come from actual experiment output.

# 26. IMPORTANT TECHNICAL CONSTRAINTS

1. This is a process supervisor, not a container runtime.
2. Do not claim that ProcessBuilder provides container isolation.
3. Do not claim that Java's portable process APIs enforce CPU or memory quotas.
4. Distinguish real OS process observations from simulated resource measurements.
5. Do not terminate arbitrary processes.
6. Avoid PID reuse errors by validating saved process identity, including start time where available.
7. Prevent asynchronous process-exit callbacks from overwriting a deliberate STOPPED state.
8. Handle shutdown and concurrent recovery safely.
9. Never automatically restart a manually stopped workload.
10. Ensure event replay does not reuse the old recovery decisions when testing new policies.
11. Keep the simulator deterministic for controlled comparisons.
12. Make limitations explicit in documentation.

# 27. DEVELOPMENT SCHEDULE: EIGHT WEEKS

Week 1:
Project setup, runner interface and real process execution.

Week 2:
Lifecycle state machine, process registry, persistence and CLI.

Week 3:
Recovery strategies and reconciliation engine.

Week 4:
Simulation engine and simulated worker nodes.

Week 5:
Chaos injection and metrics collection.

Week 6:
Event recording, incident grouping and replay engine.

Week 7:
Policy evaluation, reports and integration testing.

Week 8:
Bug fixing, optional JavaFX dashboard, documentation and final presentation.

Prioritize the working core over optional features.

# 28. HOW THE AI MUST WORK WITH ME

Follow these development rules.

1. Work one phase at a time.
2. Before implementation, explain the architecture of that phase.
3. Identify dependencies on previously implemented modules.
4. Generate complete source files, not disconnected code fragments.
5. Include correct package declarations and imports.
6. Explain every important class, interface and method.
7. Include exact Maven commands to build and test.
8. Provide expected terminal output.
9. Include unit tests for important behaviour.
10. Never silently change existing architecture.
11. Before changing an existing file, explain why the change is needed.
12. Preserve working code wherever possible.
13. Identify thread-safety issues.
14. Identify operating-system-specific behaviour.
15. Never claim code has been tested unless it has actually been executed.
16. When errors occur, diagnose the root cause before proposing a fix.
17. Keep a clear list of completed, pending and optional features.
18. Do not introduce additional technologies without explaining why.
19. Avoid unnecessary abstraction and overengineering.
20. Keep the project achievable within eight weeks.

For every implementation phase, provide:

A. Objective.

B. Architecture.

C. Class responsibilities.

D. Complete code.

E. File locations.

F. Build commands.

G. Test commands.

H. Expected output.

I. Common errors and debugging guidance.

J. Completion checklist.

Do not move to the next phase until the current phase has been validated or its remaining limitations have been explicitly documented.

# 29. FINAL DELIVERABLES

The final project should contain:

- Complete Maven source project.
- Working CLI.
- Real process management.
- Simulated execution engine.
- Multiple recovery strategies.
- Reconciliation engine.
- Chaos injector.
- Event recorder.
- Incident replay engine.
- Policy comparison engine.
- Structured experiment reports.
- Automated unit tests.
- Architecture diagram.
- UML class diagram.
- Sequence diagrams.
- OOP and design-pattern explanation.
- Project documentation.
- Demonstration scenarios.
- Experimental results and graphs.

A JavaFX dashboard is a desirable additional deliverable, but not a reason to delay the core engine.

# 30. FINAL PROJECT GOAL

The completed system should demonstrate the following scenario:

A user deploys an application.

ContainerCraft launches it as a real OS process.

The application crashes.

ContainerCraft detects the failure and applies its configured recovery strategy.

The event recorder stores the incident.

The user opens the incident and requests a replay.

The simulation engine reproduces the failure conditions.

The evaluation engine tests alternative recovery strategies.

A comparison report identifies which strategy performs best for that scenario.

The system recommends a better recovery strategy and asks for user approval before applying it.

The result is a Java-based process orchestration and resilience-testing platform that demonstrates practical OOP, concurrency, process management, simulation, failure recovery, event-driven architecture and experimental systems evaluation.

**Start by reviewing this specification, identifying any architectural contradictions or implementation risks, and proposing the detailed Phase 1 design. Do not generate the entire project immediately.**