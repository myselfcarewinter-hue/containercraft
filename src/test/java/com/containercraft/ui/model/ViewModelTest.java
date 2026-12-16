package com.containercraft.ui.model;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.control.WorkloadView;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventType;
import com.containercraft.evaluation.WorkloadMetrics;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The desktop app's view-models: pure classes that turn service data into what the screens show. */
class ViewModelTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private static InstanceView inst(String id, String workload, LifecycleState s, int restarts, Integer exit) {
        return new InstanceView(id, workload, s, 100, null, restarts + 1, restarts,
                s == LifecycleState.RUNNING ? Duration.ofSeconds(5) : null, exit, null, "", null);
    }

    private static WorkloadView view(String name, int desired, boolean stopped, InstanceView... instances) {
        WorkloadConfig c = WorkloadConfig.builder(name).command("python", "x.py").desiredInstances(desired).build();
        return new WorkloadView(c, stopped, List.of(instances));
    }

    private static WorkloadMetrics metrics(String name, double availability, int restarts, Duration downtime) {
        return new WorkloadMetrics(name, 1, Duration.ofMinutes(1), downtime, availability, 0, restarts, 0, 0, 0, 0, 0,
                0, 0, 0, Optional.empty(), Optional.empty(), Optional.empty(), List.of());
    }

    // ------------------------------------------------------------------ FleetSummary

    @Test
    void summaryCountsStatesAndListsProblemsWorstFirst() {
        List<WorkloadView> views = List.of(
                view("web", 2, false, inst("web-1", "web", LifecycleState.RUNNING, 0, null),
                        inst("web-2", "web", LifecycleState.UNHEALTHY, 0, null)),
                view("job", 1, false, inst("job-1", "job", LifecycleState.CRASH_LOOP, 5, 3)),
                view("old", 1, true, inst("old-1", "old", LifecycleState.STOPPED, 0, 0)));
        FleetSummary s = FleetSummary.of(views, List.of(
                metrics("web", 0.9, 1, Duration.ofSeconds(6)),
                metrics("job", 0.5, 5, Duration.ofSeconds(30)),
                metrics("old", 1.0, 0, Duration.ZERO)));

        assertEquals(3, s.workloads());
        assertEquals(1, s.stopped());
        assertEquals(3, s.desired(), "stopped workloads do not count as desired");
        assertEquals(1, s.up());
        assertEquals(2, s.problems());
        assertEquals(6, s.restarts());
        assertEquals(Duration.ofSeconds(36), s.downtime());
        assertEquals(0.7, s.availability().orElseThrow(), 1e-9, "mean of the running workloads only");
        assertEquals("job-1", s.attention().get(0).instanceId(), "crash loop before unhealthy");
        assertTrue(s.attention().get(0).detail().contains("last exit code 3"));
        assertFalse(s.healthy());
    }

    /** Hand test of the installed app: a stopped workload kept adding "downtime" on the Dashboard. */
    @Test
    void aStoppedWorkloadAddsNoDowntimeAndTheCrashLoopTextDoesNotGuessTheAttempts() {
        List<WorkloadView> views = List.of(
                view("job", 1, false, inst("job-1", "job", LifecycleState.CRASH_LOOP, 10, 3)),
                view("old", 1, true));
        FleetSummary s = FleetSummary.of(views, List.of(
                metrics("job", 0.5, 10, Duration.ofSeconds(30)),
                metrics("old", 0.0, 0, Duration.ofMinutes(1))));
        assertEquals(Duration.ofSeconds(30), s.downtime(), "only the running workload counts");
        assertEquals("Restart strategy gave up (last exit code 3); 10 restarts in total. Start it again when fixed.",
                s.attention().get(0).detail());

        FleetSummary allStopped = FleetSummary.of(List.of(view("old", 1, true)),
                List.of(metrics("old", 0.0, 0, Duration.ofMinutes(1))));
        assertEquals(Duration.ZERO, allStopped.downtime());
        assertTrue(allStopped.availability().isEmpty());
    }

    @Test
    void emptyFleetHasNoAvailability() {
        FleetSummary s = FleetSummary.of(List.of(), List.of());
        assertEquals(0, s.workloads());
        assertTrue(s.availability().isEmpty(), "no number is invented");
        assertTrue(s.healthy());
    }

    // ------------------------------------------------------------------ History

    @Test
    void historyKeepsTheNewestSamplesAndCountsRecentRestarts() {
        History h = new History(3);
        for (int i = 0; i < 5; i++) {
            FleetSummary s = new FleetSummary(1, 0, 1, 1, 0, 0, i * 2, Duration.ZERO, Optional.empty(), List.of());
            h.add(T0.plusSeconds(60L * i), s);
        }
        assertEquals(3, h.samples().size());
        assertEquals(T0.plusSeconds(120), h.samples().get(0).at(), "oldest two dropped");
        assertEquals(2, h.restartsWithin(Duration.ofMinutes(1)), "8 - 6 within the last minute");
        assertEquals(4, h.restartsWithin(Duration.ofMinutes(10)), "8 - 4: only what is still in the history");
    }

    // ------------------------------------------------------------------ WorkloadStatus

    @Test
    void workloadStatusPrefersTheWorstProblem() {
        assertEquals(new WorkloadStatus(WorkloadStatus.Level.BAD, "Crash loop"), WorkloadStatus.of(view("a", 2, false,
                inst("a-1", "a", LifecycleState.UNHEALTHY, 0, null), inst("a-2", "a", LifecycleState.CRASH_LOOP, 3, 1))));
        assertEquals(WorkloadStatus.Level.IDLE, WorkloadStatus.of(view("a", 1, true,
                inst("a-1", "a", LifecycleState.STOPPED, 0, 0))).level());
        assertEquals(new WorkloadStatus(WorkloadStatus.Level.GOOD, "Running"), WorkloadStatus.of(view("a", 1, false,
                inst("a-1", "a", LifecycleState.RUNNING, 0, null))));
        assertEquals("1 of 2 running", WorkloadStatus.of(view("a", 2, false,
                inst("a-1", "a", LifecycleState.RUNNING, 0, null), inst("a-2", "a", LifecycleState.STARTING, 0, null))).label());
        assertEquals("Restarting", WorkloadStatus.of(view("a", 1, false,
                inst("a-1", "a", LifecycleState.BACKOFF, 1, 1))).label());
    }

    // ------------------------------------------------------------------ DeployForm

    private static DeployForm form(String name, String command, String instances, String strategy) {
        return new DeployForm(name, command, "", instances, strategy, "", "", "250", "128");
    }

    @Test
    void validFormBuildsTheSameConfigAsTheShell() {
        DeployForm f = new DeployForm("web", "python \"my app.py\" --port 8080", "", "2",
                "backoff:initial=1s,max=30s", "8080", "MODE=dev\n\nLEVEL=info", "500", "256");
        DeployForm.Result r = f.validate(Set.of());
        assertTrue(r.ok(), () -> r.errors().toString());
        WorkloadConfig c = r.config().orElseThrow();
        assertEquals(List.of("python", "my app.py", "--port", "8080"), c.command());
        assertEquals(2, c.desiredInstances());
        assertEquals("tcp:8080", c.healthCheck().spec());
        assertEquals(Map.of("MODE", "dev", "LEVEL", "info"), c.environment());
        assertEquals(500, c.resources().cpuMillicores());
    }

    @Test
    void invalidFieldsGetOneMessageEach() {
        DeployForm.Result r = new DeployForm("Web!", "python \"broken", "", "x", "", "70000", "NOEQUALS", "0", "128")
                .validate(Set.of());
        assertFalse(r.ok());
        assertEquals(Set.of(DeployForm.NAME, DeployForm.COMMAND, DeployForm.INSTANCES, DeployForm.STRATEGY,
                DeployForm.HEALTH, DeployForm.ENV, DeployForm.CPU), r.errors().keySet());
    }

    @Test
    void takenNameAndBadStrategyAreRejected(@TempDir Path dir) {
        assertTrue(form("web", "python a.py", "1", "on-failure").validate(Set.of("web")).errors()
                .get(DeployForm.NAME).contains("already exists"));
        DeployForm.Result r = form("api", "python a.py", "1", "sometimes").validate(Set.of());
        assertTrue(r.errors().get(DeployForm.STRATEGY).contains("unknown restart strategy"), r.errors().toString());
        DeployForm missingDir = new DeployForm("api", "python a.py", dir.resolve("nope").toString(), "1",
                "on-failure", "", "", "250", "128");
        assertTrue(missingDir.validate(Set.of()).errors().containsKey(DeployForm.DIR));
    }

    // ------------------------------------------------------------------ EventText

    private static DomainEvent event(EventType type, String instance, Map<String, String> data) {
        return new DomainEvent("e1", type, T0, "web", instance, null, data);
    }

    @Test
    void eventsReadAsPlainSentences() {
        DomainEvent crash = event(EventType.PROCESS_CRASHED, "web-1",
                Map.of("from", "RUNNING", "to", "FAILED", "exitCode", "3", "reason", "exited with code 3"));
        assertEquals("web-1 crashed", EventText.title(crash));
        assertEquals("exit code 3 · exited with code 3", EventText.detail(crash));
        assertEquals(EventText.Tone.BAD, EventText.tone(crash));
        DomainEvent crash2 = event(EventType.PROCESS_CRASHED, "web-1",
                Map.of("exitCode", "3", "reason", "exit code 3 after 2364ms"));
        assertEquals("exit code 3 after 2364ms", EventText.detail(crash2), "the exit code is not repeated");

        DomainEvent scaled = event(EventType.WORKLOAD_SCALED, null, Map.of("instances", "3", "reason", "scale to 3"));
        assertEquals("web scaled to 3", EventText.title(scaled));
        assertEquals(EventText.Tone.INFO, EventText.tone(scaled));
        assertEquals(EventText.Tone.GOOD, EventText.tone(event(EventType.RESTART_COMPLETED, "web-1", Map.of())));
        assertEquals("web-1 running again", EventText.title(event(EventType.RESTART_COMPLETED, "web-1", Map.of())),
                "not 'recovered': that needs the stability window");
    }
}
