package com.containercraft.evaluation;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 7: weighted, normalized scoring; every expected score is worked out by hand in the comments. */
class RecommendationEngineTest {

    private final RecommendationEngine engine = new RecommendationEngine();

    /** One run: downtime in seconds, wasted restarts, restarts, and the recovery times in seconds. */
    static RunMetrics run(long downtimeS, int wasted, int restarts, int unrecovered, long... recoveriesS) {
        List<Duration> rec = java.util.Arrays.stream(recoveriesS).mapToObj(Duration::ofSeconds).toList();
        return new RunMetrics(1, Duration.ofMinutes(10), Duration.ofSeconds(downtimeS), restarts, restarts, wasted, 0,
                rec, rec.size(), unrecovered, 0);
    }

    static ComparisonReport report(Map<String, RunMetrics> runs) {
        return new ComparisonReport("t", Instant.parse("2026-12-10T00:00:00Z"), "chaos", "test", Map.of(), List.of(1L),
                runs.entrySet().stream().map(e -> new StrategyResult(e.getKey(), List.of(e.getValue()))).toList(), List.of());
    }

    private static double score(RecommendationEngine.Recommendation r, String strategy) {
        return r.scores().stream().filter(s -> s.strategy().equals(strategy)).findFirst().orElseThrow().total();
    }

    @Test
    void minMaxNormalizationGivesTheBestOneAndTheWorstZero() {
        // downtime 10/20/30 s, wasted 2/4/6, success 100%/50%/0% -> A all best, B halfway, C all worst.
        ComparisonReport r = report(new java.util.LinkedHashMap<>(Map.of(
                "a", run(10, 2, 2, 0, 5), "b", run(20, 4, 4, 1, 5), "c", run(30, 6, 6, 1))));
        RecommendationEngine.Recommendation rec = engine.recommend(r, Weights.BALANCED, null);
        assertEquals("a", rec.recommended());
        assertEquals(1.0, score(rec, "a"), 1e-9);
        assertEquals(0.5, score(rec, "b"), 1e-9);
        assertEquals(0.0, score(rec, "c"), 1e-9);
        assertEquals(List.of("a", "b", "c"), rec.scores().stream().map(RecommendationEngine.Score::strategy).toList());
        assertFalse(rec.change(), "no current strategy given");
    }

    @Test
    void theWeightsDecideATradeOff() {
        // fast: downtime 10 s, 10 wasted; careful: downtime 20 s, 0 wasted; both recover every time (100%).
        // balanced 0.4/0.3/0.3: fast = 0.4*1 + 0.3*0 + 0.3*1 = 0.7; careful = 0 + 0.3 + 0.3 = 0.6.
        ComparisonReport r = report(new java.util.LinkedHashMap<>(Map.of(
                "fast", run(10, 10, 12, 0, 3), "careful", run(20, 0, 2, 0, 8))));
        RecommendationEngine.Recommendation balanced = engine.recommend(r, Weights.BALANCED, "careful");
        assertEquals("fast", balanced.recommended());
        assertEquals(0.7, score(balanced, "fast"), 1e-9);
        assertEquals(0.6, score(balanced, "careful"), 1e-9);
        assertTrue(balanced.change());
        String text = balanced.format();
        assertTrue(text.contains("Lowest mean downtime: 10s (next best: careful with 20s)"), text);
        assertTrue(text.contains("Trade-off: its mean wasted restarts is 10.0; best is careful with 0.0"), text);
        assertTrue(text.contains("All strategies have the same recovery success rate (100%)"), text);
        assertTrue(text.contains("Compared with the current strategy careful (score 0.600): mean downtime 20s -> 10s"), text);
        assertTrue(text.contains("not machine learning"), text);
        assertTrue(text.contains("careful *"), "the current strategy is marked: " + text);

        assertEquals("careful", engine.recommend(r, Weights.parse("fewest-restarts"), null).recommended());
        // 0.3 / 0.7 / 0: fast = 0.3, careful = 0.7.
        RecommendationEngine.Recommendation custom = engine.recommend(r, Weights.parse("0.3,0.7,0"), null);
        assertEquals("careful", custom.recommended());
        assertEquals(0.7, score(custom, "careful"), 1e-9);
        assertEquals(List.of(RecommendationEngine.Component.RECOVERY, RecommendationEngine.Component.EFFICIENCY),
                custom.used(), "a component with weight 0 is not used");
    }

    @Test
    void aMetricMissingForOneStrategyIsLeftOutForAllAndTheWeightsAreRescaled() {
        // "quiet" had no failure episode at all: success rate not applicable.
        // Used: recovery (0.4) and efficiency (0.3, both 0 wasted -> both 1). Sum 0.7.
        // quiet = (0.4*1 + 0.3*1)/0.7 = 1; busy = (0.4*0 + 0.3*1)/0.7 = 0.428571...
        RunMetrics quiet = new RunMetrics(1, Duration.ofMinutes(10), Duration.ofSeconds(10), 0, 0, 0, 0, List.of(), 0, 0, 0);
        ComparisonReport r = report(new java.util.LinkedHashMap<>(Map.of("quiet", quiet, "busy", run(20, 0, 1, 0, 4))));
        RecommendationEngine.Recommendation rec = engine.recommend(r, Weights.BALANCED, null);
        assertEquals("quiet", rec.recommended());
        assertEquals(1.0, score(rec, "quiet"), 1e-9);
        assertEquals(0.3 / 0.7, score(rec, "busy"), 1e-9);
        assertFalse(rec.used().contains(RecommendationEngine.Component.SUCCESS));
        assertTrue(rec.format().contains("Not scored: recovery success (recovery success rate) is not applicable for quiet"),
                rec.format());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> engine.recommend(r, Weights.parse("highest-success"), null));
        assertTrue(e.getMessage().contains("no metric can be compared"), e.getMessage());
    }

    @Test
    void tiesGoToTheCurrentStrategyThenToFewerRestarts() {
        ComparisonReport r = report(new java.util.LinkedHashMap<>(Map.of(
                "x", run(10, 1, 9, 0, 3), "y", run(10, 1, 5, 0, 3))));
        RecommendationEngine.Recommendation withCurrent = engine.recommend(r, Weights.BALANCED, "x");
        assertEquals("x", withCurrent.recommended(), "equal scores: no needless change");
        assertFalse(withCurrent.change());
        assertTrue(withCurrent.format().contains("already the best for these weights: keep it"));
        assertTrue(withCurrent.format().contains("Weak evidence"), "a tie is reported as weak evidence");
        assertEquals("y", engine.recommend(r, Weights.BALANCED, null).recommended(), "then fewer mean restarts");
        assertTrue(engine.recommend(r, Weights.BALANCED, "z").format().contains("was not part of this evaluation"));
    }

    @Test
    void whenNothingRecoveredTheRecommendationWarnsThatRestartsCannotFixIt() {
        ComparisonReport r = report(new java.util.LinkedHashMap<>(Map.of("a", run(30, 9, 10, 1), "b", run(50, 2, 3, 1))));
        String text = engine.recommend(r, Weights.BALANCED, null).format();
        assertTrue(text.contains("no strategy recovered"), text);
    }

    @Test
    void weightsAreParsedAndValidated() {
        assertEquals(Weights.BALANCED, Weights.parse("balanced"));
        assertEquals(new Weights(1, 0, 0), Weights.parse("Lowest-Downtime"));
        assertEquals(new Weights(0.5, 0.25, 0.25), Weights.parse("0.5, 0.25, 0.25"));
        assertThrows(IllegalArgumentException.class, () -> Weights.parse("0,0,0"));
        assertThrows(IllegalArgumentException.class, () -> Weights.parse("-1,1,1"));
        assertThrows(IllegalArgumentException.class, () -> Weights.parse("1,2"));
        assertThrows(IllegalArgumentException.class, () -> Weights.parse("fast"));
        assertEquals(Optional.of(0.5), new StrategyResult("s", List.of(run(1, 0, 0, 1, 2))).recoverySuccessRate());
    }
}
