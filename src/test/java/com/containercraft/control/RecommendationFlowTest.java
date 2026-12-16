package com.containercraft.control;

import com.containercraft.cli.CLIApplication;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.Weights;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventLog;
import com.containercraft.events.EventType;
import com.containercraft.incident.IncidentManager;
import com.containercraft.model.InstanceView;
import com.containercraft.testapps.JavaCommand;
import com.containercraft.util.TestFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static com.containercraft.lifecycle.LifecycleState.CRASH_LOOP;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 7 integration test with real child processes: a crash loop is recorded, becomes an incident,
 * is evaluated against other strategies, and a recommendation is applied only after approval.
 */
class RecommendationFlowTest {

    private static final String RECORDED = "backoff:initial=200ms,max=1s,attempts=2";
    private static final String ALWAYS = "always:delay=200ms";

    private Path dataDir;
    private OrchestrationService service;

    @BeforeEach
    void setUp() throws IOException {
        dataDir = Files.createTempDirectory("cc-recommend-test");
        service = OrchestrationService.create(dataDir);
        service.startSupervision(new OrchestrationService.Settings(Duration.ofMillis(500), Duration.ofMillis(200)));
    }

    @AfterEach
    void tearDown() throws IOException {
        service.close();
        TestFiles.deleteRecursively(dataDir);
    }

    private void await(String name, Predicate<InstanceView> condition, String what) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.test(service.status(name).instances().get(0))) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what + "; now " + service.status(name).instances().get(0));
            }
            Thread.sleep(20);
        }
    }

    /** A real process that exits with code 3 after 300 ms; backoff gives up after 2 restarts. */
    private void crashLoop(String name) throws Exception {
        service.deploy(WorkloadConfig.builder(name).command(JavaCommand.of("exit", "3", "300")).restartStrategy(RECORDED).build());
        await(name, v -> v.state() == CRASH_LOOP, "crash loop");
        // Stay in the crash loop for a while: the open incident is observed until "now", and the replay of a
        // fault that never ended uses that same window. Long enough that backoff has clearly given up.
        Thread.sleep(2000);
    }

    private List<DomainEvent> logged() throws IOException {
        return EventLog.read(dataDir.resolve("events.jsonl")).stream().map(EventLog.Stored::event).toList();
    }

    @Test
    void aRecommendationIsAppliedOnlyAfterApprovalAndIsRecorded() throws Exception {
        crashLoop("pay");
        OrchestrationService.RecommendationResult res = service.recommend("pay", null, List.of(ALWAYS), Weights.BALANCED);

        // The fault never ended (it crashes every time), so nothing recovers; always keeps the service up the
        // longest between crashes: balanced = 0.4*1 + 0.3*0 + 0.3*1 = 0.7 against 0.3 + 0.3 = 0.6 for backoff.
        assertEquals("INC-001", res.incidentId());
        assertEquals(ALWAYS, res.recommendation().recommended());
        assertTrue(res.recommendation().change());
        assertTrue(res.recommendation().format().contains("no strategy recovered"), res.recommendation().format());
        assertEquals(3, res.files().size());
        assertTrue(res.files().stream().allMatch(Files::exists));
        assertTrue(res.files().get(0).startsWith(dataDir.resolve("reports")));
        assertEquals(res.report(), ComparisonReport.read(res.files().get(0)), "the report file holds the same report");
        assertEquals(List.of(RECORDED, ALWAYS), res.report().results().stream().map(r -> r.strategy()).toList());

        assertEquals(RECORDED, service.status("pay").config().restartStrategy(), "nothing changes before approval");
        assertTrue(service.pendingRecommendation().isPresent());

        String msg = service.approveRecommendation();
        assertTrue(msg.contains("strategy of pay is now " + ALWAYS), msg);
        assertEquals(ALWAYS, service.status("pay").config().restartStrategy());
        assertTrue(service.pendingRecommendation().isEmpty());
        assertThrows(IllegalArgumentException.class, service::approveRecommendation, "approve works once");

        List<DomainEvent> events = logged();
        List<EventType> types = events.stream().map(DomainEvent::type).toList();
        int made = types.indexOf(EventType.RECOMMENDATION_MADE);
        int changed = types.lastIndexOf(EventType.STRATEGY_CHANGED);
        int approved = types.indexOf(EventType.RECOMMENDATION_APPROVED);
        assertTrue(made >= 0 && made < changed && changed < approved, types.toString());
        assertEquals(ALWAYS, events.get(made).data().get("recommended"));
        assertTrue(events.get(changed).data().get("reason").startsWith("approved recommendation rec-pay-inc-001-"));
        assertEquals(java.util.Optional.of(ALWAYS), IncidentManager.currentStrategy(events, "pay"),
                "the log knows the new strategy");

        // The approved strategy survives a restart of ContainerCraft.
        service.close();
        service = OrchestrationService.create(dataDir);
        service.restore(false);
        assertEquals(ALWAYS, service.status("pay").config().restartStrategy());
    }

    @Test
    void rejectingOrAChangeInBetweenLeavesTheStrategyAlone() throws Exception {
        crashLoop("api");
        service.recommend("api", "INC-001", List.of(ALWAYS), Weights.BALANCED);
        assertTrue(service.rejectRecommendation().contains("api keeps " + RECORDED));
        assertEquals(RECORDED, service.status("api").config().restartStrategy());
        assertTrue(logged().stream().anyMatch(e -> e.type() == EventType.RECOMMENDATION_REJECTED));
        assertThrows(IllegalArgumentException.class, service::rejectRecommendation);

        service.recommend("api", null, List.of(ALWAYS), Weights.BALANCED);
        service.setStrategy("api", "always:delay=100ms");     // the user changed it by hand meanwhile
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, service::approveRecommendation);
        assertTrue(e.getMessage().contains("changed to always:delay=100ms after the recommendation"), e.getMessage());
        assertEquals("always:delay=100ms", service.status("api").config().restartStrategy());

        // Fewest wasted restarts: the recorded backoff stops after exactly 2 restarts, both always strategies keep
        // restarting for the whole window. It differs from the current strategy, so it waits for approval.
        OrchestrationService.RecommendationResult keep = service.recommend("api", null, List.of(ALWAYS),
                Weights.parse("fewest-restarts"));
        assertEquals(RECORDED, keep.recommendation().recommended(), keep.recommendation().format());
        assertTrue(keep.pending().isPresent(), "differs from the current always:delay=100ms strategy");

        assertThrows(IllegalArgumentException.class, () -> service.recommend("ghost", null, List.of(), Weights.BALANCED));
        service.deploy(WorkloadConfig.builder("calm").command(JavaCommand.of("sleep", "60000")).build());
        IllegalArgumentException none = assertThrows(IllegalArgumentException.class,
                () -> service.recommend("calm", null, List.of(), Weights.BALANCED));
        assertTrue(none.getMessage().contains("no recorded incident yet"), none.getMessage());
    }

    @Test
    void theShellDrivesTheWholeFlow() throws Exception {
        crashLoop("web");
        String script = String.join("\n",
                "approve",
                "recommend web --compare " + ALWAYS + " --weights balanced",
                "approve",
                "status web",
                "recommend web --weights nonsense",
                "exit");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new CLIApplication(service, new BufferedReader(new StringReader(script)),
                new PrintStream(bytes, true, StandardCharsets.UTF_8), false).run();
        String out = bytes.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("nothing to approve"), out);
        assertTrue(out.contains("Recommended: " + ALWAYS), out);
        assertTrue(out.contains("Type 'approve' to switch web from " + RECORDED + " to " + ALWAYS), out);
        assertTrue(out.contains("approved: strategy of web is now " + ALWAYS), out);
        assertTrue(out.contains("strategy=" + ALWAYS), out);
        assertTrue(out.contains("weights: give an objective"), out);
    }
}
