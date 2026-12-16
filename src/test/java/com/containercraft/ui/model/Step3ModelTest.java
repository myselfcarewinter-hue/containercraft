package com.containercraft.ui.model;

import com.containercraft.evaluation.ComparisonReport;
import com.containercraft.evaluation.RecommendationEngine;
import com.containercraft.evaluation.RunMetrics;
import com.containercraft.evaluation.StrategyResult;
import com.containercraft.evaluation.Weights;
import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventType;
import com.containercraft.model.Incident;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GUI step 3 view-models: incident labels/filter/markers, policy charts and the comparison form. */
class Step3ModelTest {

    private static final Instant T0 = Instant.parse("2026-12-12T10:00:00Z");

    private static Incident incident(String id, String workload, int startS, Incident.Status status, Incident.Kind kind,
                                     Integer endS) {
        Optional<Instant> end = Optional.ofNullable(endS).map(s -> T0.plusSeconds(s));
        return new Incident(id, workload, T0.plusSeconds(startS), end, status, kind, "crash (exit code 3)", "exit code 3",
                "always", Optional.empty(), Set.of(workload + "-1"), 1, 3, 2, kind == Incident.Kind.CRASH_LOOP ? 1 : 0,
                Duration.ofSeconds(12), end.orElse(T0.plusSeconds(startS + 100)), List.of(), List.of(), List.of(),
                Duration.ofMillis(300), end.isPresent() ? "recovered" : "");
    }

    private static DomainEvent event(EventType type, String workload, int atS) {
        return new DomainEvent("e" + atS, type, T0.plusSeconds(atS), workload, workload + "-1", null, Map.of());
    }

    @Test
    void incidentLabelsAndSeverity() {
        Incident open = incident("INC-001", "flaky", 0, Incident.Status.OPEN, Incident.Kind.CRASH_LOOP, null);
        Incident done = incident("INC-002", "web", 0, Incident.Status.RESOLVED, Incident.Kind.SINGLE_FAILURE, 40);
        assertEquals("Crash loop", IncidentView.kind(open.kind()));
        assertEquals(WorkloadStatus.Level.BAD, IncidentView.level(open), "an open crash loop is bad");
        assertEquals(WorkloadStatus.Level.GOOD, IncidentView.level(done));
        assertEquals("ongoing", IncidentView.recovery(open));
        assertEquals(com.containercraft.util.Durations.format(Duration.ofSeconds(40)), IncidentView.recovery(done));
    }

    @Test
    void filterKeepsNewestFirstAndAppliesWorkloadAndStatus() {
        List<Incident> all = List.of(
                incident("INC-001", "a", 0, Incident.Status.RESOLVED, Incident.Kind.SINGLE_FAILURE, 10),
                incident("INC-002", "b", 20, Incident.Status.OPEN, Incident.Kind.REPEATED_FAILURE, null),
                incident("INC-003", "a", 50, Incident.Status.OPEN, Incident.Kind.CRASH_LOOP, null));
        assertEquals(List.of("INC-003", "INC-002", "INC-001"), IncidentView.filter(all, null, null).stream().map(Incident::id).toList());
        assertEquals(List.of("INC-003", "INC-001"), IncidentView.filter(all, "a", null).stream().map(Incident::id).toList());
        assertEquals(List.of("INC-003"), IncidentView.filter(all, "a", Incident.Status.OPEN).stream().map(Incident::id).toList());
    }

    @Test
    void markersSitAlongTheIncidentSpanAndIgnoreOtherWorkloads() {
        Incident i = incident("INC-001", "flaky", 0, Incident.Status.RESOLVED, Incident.Kind.REPEATED_FAILURE, 100);
        List<DomainEvent> log = List.of(
                event(EventType.PROCESS_CRASHED, "flaky", 0),
                event(EventType.RESTART_STARTED, "flaky", 25),
                event(EventType.PROCESS_CRASHED, "other", 30),              // another workload
                event(EventType.WORKLOAD_SCALED, "flaky", 40),              // not a marker
                event(EventType.CRASH_LOOP_ENTERED, "flaky", 50),
                event(EventType.RESTART_COMPLETED, "flaky", 100),
                event(EventType.PROCESS_CRASHED, "flaky", 200));            // after the end
        List<DomainEvent> tl = IncidentView.timeline(i, log);
        assertEquals(5, tl.size(), "flaky events from start to end only");
        List<IncidentView.Marker> m = IncidentView.markers(i, tl);
        assertEquals(List.of(IncidentView.MarkerType.FAILURE, IncidentView.MarkerType.RESTART,
                IncidentView.MarkerType.GAVE_UP, IncidentView.MarkerType.RECOVERED), m.stream().map(IncidentView.Marker::type).toList());
        assertEquals(0.0, m.get(0).position(), 1e-9);
        assertEquals(0.25, m.get(1).position(), 1e-9);
        assertEquals(1.0, m.get(3).position(), 1e-9);
    }

    private static RunMetrics run(long downtimeS, int wasted, int unrecovered, long... rec) {
        List<Duration> r = java.util.Arrays.stream(rec).mapToObj(Duration::ofSeconds).toList();
        return new RunMetrics(1, Duration.ofMinutes(10), Duration.ofSeconds(downtimeS), 5, 5, wasted, 0, r, r.size(),
                unrecovered, 0);
    }

    @Test
    void policyChartsFollowScoreOrderAndMarkBestAndCurrent() {
        ComparisonReport report = new ComparisonReport("rec", T0, "incident", "s", Map.of(), List.of(1L), List.of(
                new StrategyResult("always", List.of(run(60, 4, 0, 3))),
                new StrategyResult("backoff", List.of(run(20, 1, 0, 5)))), List.of());
        RecommendationEngine.Recommendation rec = new RecommendationEngine().recommend(report, Weights.BALANCED, "always");
        assertEquals("backoff", rec.recommended());
        List<PolicyCharts.Chart> charts = PolicyCharts.of(report, rec);
        assertEquals(List.of("Score", "Mean downtime", "Wasted restarts", "Recovery success"),
                charts.stream().map(PolicyCharts.Chart::title).toList());
        for (PolicyCharts.Chart c : charts) {
            assertEquals(List.of("backoff", "always"), c.bars().stream().map(PolicyCharts.Bar::strategy).toList(), c.title());
            assertTrue(c.bars().get(1).current());
        }
        // backoff is better on score, downtime and wasted restarts; both recovered every episode (a tie).
        for (int k = 0; k < 3; k++) {
            assertTrue(charts.get(k).bars().get(0).best(), charts.get(k).title());
            assertFalse(charts.get(k).bars().get(1).best(), charts.get(k).title());
        }
        assertTrue(charts.get(3).bars().stream().noneMatch(PolicyCharts.Bar::best), "a tie highlights nothing");
        PolicyCharts.Chart downtime = charts.get(1);
        assertEquals("20s", downtime.bars().get(0).text());
        assertEquals(60_000, downtime.bars().get(1).value(), 1e-9);
        assertEquals("100%", charts.get(3).bars().get(0).text());
    }

    /** Hand test: "Wasted restarts (lower is better)" highlighted the recommended strategy's 173.0, the worst value. */
    @Test
    void eachMetricChartHighlightsItsOwnBestValueNotTheRecommendation() {
        ComparisonReport report = new ComparisonReport("rec", T0, "incident", "s", Map.of(), List.of(1L), List.of(
                new StrategyResult("always", List.of(run(10, 9, 0, 3))),      // least downtime, most waste
                new StrategyResult("backoff", List.of(run(60, 1, 0, 5)))), List.of());
        RecommendationEngine.Recommendation rec = new RecommendationEngine().recommend(report, Weights.OBJECTIVES.get("lowest-downtime"), "backoff");
        assertEquals("always", rec.recommended());
        List<PolicyCharts.Chart> charts = PolicyCharts.of(report, rec);
        PolicyCharts.Chart wasted = charts.get(2);
        PolicyCharts.Bar alwaysBar = wasted.bars().stream().filter(b -> b.strategy().equals("always")).findFirst().orElseThrow();
        PolicyCharts.Bar backoffBar = wasted.bars().stream().filter(b -> b.strategy().equals("backoff")).findFirst().orElseThrow();
        assertFalse(alwaysBar.best(), "9 wasted restarts is the worst value");
        assertTrue(backoffBar.best());
        assertTrue(charts.get(0).bars().get(0).best(), "the Score chart highlights the recommendation");
    }

    @Test
    void notApplicableMetricShowsADashNotZero() {
        ComparisonReport report = new ComparisonReport("rec", T0, "incident", "s", Map.of(), List.of(1L), List.of(
                new StrategyResult("always", List.of(run(0, 0, 0))),          // nothing failed: no success rate
                new StrategyResult("backoff", List.of(run(20, 1, 0, 5)))), List.of());
        RecommendationEngine.Recommendation rec = new RecommendationEngine().recommend(report, Weights.BALANCED, "always");
        PolicyCharts.Bar always = PolicyCharts.of(report, rec).get(3).bars().stream()
                .filter(b -> b.strategy().equals("always")).findFirst().orElseThrow();
        assertFalse(always.applicable());
        assertEquals("-", always.text());
    }

    @Test
    void formChecksTheStrategies() {
        assertTrue(PolicyForm.choose(List.of(), "").error().isPresent(), "nothing ticked");
        assertTrue(PolicyForm.choose(List.of("on-failure"), "sometimes").error().orElseThrow().contains("not a valid strategy"));
        PolicyForm.Choice ok = PolicyForm.choose(List.of("on-failure"), " backoff:initial=2s,max=1m,attempts=8 ");
        assertEquals(List.of("on-failure", "backoff:initial=2s,max=1m,attempts=8"), ok.alternatives());
        assertEquals(List.of("on-failure"), PolicyForm.choose(List.of("on-failure"), "on-failure").alternatives(), "no duplicate");
        assertEquals(4, PolicyForm.GOALS.size());
        PolicyForm.OFFERED.forEach(com.containercraft.recovery.StrategyFactory::validate);
    }
}
