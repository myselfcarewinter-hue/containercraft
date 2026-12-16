package com.containercraft.recovery;

import com.containercraft.runner.ExitInfo;
import com.containercraft.util.Durations;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests: strategies are plain objects, time is passed in. */
class RestartStrategyTest {

    private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");

    /** An unexpected exit at {@code at} after running for {@code uptime}. */
    private static ExitInfo exit(int code, Instant at, Duration uptime) {
        return new ExitInfo("svc-1", 100, code, false, at.minus(uptime), at);
    }

    private static ExitInfo crash(Instant at) {
        return exit(1, at, Duration.ofMillis(500));
    }

    // ---------------------------------------------------------------- always / on-failure

    @Test
    void alwaysRestartsEvenAfterCleanExit() {
        AlwaysRestart s = new AlwaysRestart(Duration.ofSeconds(2));
        RestartDecision.Restart d = assertInstanceOf(RestartDecision.Restart.class, s.decide(exit(0, T0, Duration.ofSeconds(1)), T0));
        assertEquals(Duration.ofSeconds(2), d.delay());
        assertInstanceOf(RestartDecision.Restart.class, s.decide(crash(T0), T0));
    }

    @Test
    void onFailureRestartsOnlyOnNonZeroExit() {
        OnFailureRestart s = new OnFailureRestart(Duration.ofSeconds(1));
        assertInstanceOf(RestartDecision.Restart.class, s.decide(exit(3, T0, Duration.ofSeconds(1)), T0));
        assertInstanceOf(RestartDecision.NoRestart.class, s.decide(exit(0, T0, Duration.ofSeconds(1)), T0));
    }

    // ---------------------------------------------------------------- exponential backoff

    @Test
    void backoffDoublesUpToTheMaximum() {
        ExponentialBackoff s = new ExponentialBackoff(Duration.ofSeconds(1), Duration.ofSeconds(8), 2, 0, Duration.ofSeconds(30));
        List<Duration> delays = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            delays.add(((RestartDecision.Restart) s.decide(crash(T0.plusSeconds(i)), T0.plusSeconds(i))).delay());
        }
        assertEquals(List.of(1L, 2L, 4L, 8L, 8L, 8L), delays.stream().map(Duration::toSeconds).toList());
    }

    @Test
    void backoffGivesUpAfterMaxAttempts() {
        ExponentialBackoff s = new ExponentialBackoff(Duration.ofSeconds(1), Duration.ofSeconds(30), 2, 3, Duration.ofSeconds(30));
        for (int i = 0; i < 3; i++) {
            assertInstanceOf(RestartDecision.Restart.class, s.decide(crash(T0), T0));
        }
        RestartDecision.GiveUp g = assertInstanceOf(RestartDecision.GiveUp.class, s.decide(crash(T0), T0));
        assertTrue(g.reason().contains("3 restarts"), g.reason());
        assertEquals("attempt 3/3", s.stateSummary());
    }

    @Test
    void backoffResetsAfterAStableRun() {
        ExponentialBackoff s = new ExponentialBackoff(Duration.ofSeconds(1), Duration.ofSeconds(30), 2, 3, Duration.ofSeconds(30));
        s.decide(crash(T0), T0);
        s.decide(crash(T0), T0);
        assertEquals(2, s.attempts());
        // This run stayed up for 40 s (>= reset of 30 s): a healthy run, so start from 1 s again.
        RestartDecision.Restart d = (RestartDecision.Restart) s.decide(exit(1, T0, Duration.ofSeconds(40)), T0);
        assertEquals(Duration.ofSeconds(1), d.delay());
        assertEquals(1, s.attempts());
    }

    @Test
    void backoffRejectsBadParameters() {
        assertThrows(IllegalArgumentException.class,
                () -> new ExponentialBackoff(Duration.ofSeconds(5), Duration.ofSeconds(1), 2, 0, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new ExponentialBackoff(Duration.ofSeconds(1), Duration.ofSeconds(5), 0.5, 0, Duration.ZERO));
    }

    // ---------------------------------------------------------------- circuit breaker

    private static CircuitBreaker breaker(int maxOpen) {
        // 3 failures within 60 s open it for 30 s; a run of 10 s or more counts as stable.
        return new CircuitBreaker(3, Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofSeconds(10), maxOpen);
    }

    @Test
    void breakerOpensAfterThresholdFailuresWithinWindow() {
        CircuitBreaker b = breaker(0);
        assertInstanceOf(RestartDecision.Restart.class, b.decide(crash(T0), T0));
        assertInstanceOf(RestartDecision.Restart.class, b.decide(crash(T0.plusSeconds(5)), T0.plusSeconds(5)));
        RestartDecision.Wait w = assertInstanceOf(RestartDecision.Wait.class,
                b.decide(crash(T0.plusSeconds(10)), T0.plusSeconds(10)));
        assertEquals(T0.plusSeconds(40), w.until());           // 10 s + 30 s cooldown
        assertEquals(CircuitBreaker.State.OPEN, b.state());
    }

    @Test
    void failuresOutsideTheWindowDoNotCount() {
        CircuitBreaker b = breaker(0);
        b.decide(crash(T0), T0);
        b.decide(crash(T0.plusSeconds(1)), T0.plusSeconds(1));
        // 100 s later the first two have left the 60 s window: only 1 failure counts.
        assertInstanceOf(RestartDecision.Restart.class, b.decide(crash(T0.plusSeconds(100)), T0.plusSeconds(100)));
        assertEquals(CircuitBreaker.State.CLOSED, b.state());
    }

    @Test
    void halfOpenTrialFailureReopensAndStableTrialCloses() {
        CircuitBreaker b = breaker(0);
        for (int i = 0; i < 3; i++) {
            b.decide(crash(T0), T0);
        }
        assertEquals(CircuitBreaker.State.OPEN, b.state());

        b.onRestart(T0.plusSeconds(30));                       // cooldown over, trial run starts
        assertEquals(CircuitBreaker.State.HALF_OPEN, b.state());
        Instant t = T0.plusSeconds(32);
        assertInstanceOf(RestartDecision.Wait.class, b.decide(exit(1, t, Duration.ofSeconds(2)), t));  // trial failed
        assertEquals(CircuitBreaker.State.OPEN, b.state());

        b.onRestart(T0.plusSeconds(62));
        Instant later = T0.plusSeconds(200);
        RestartDecision d = b.decide(exit(1, later, Duration.ofSeconds(120)), later);  // trial ran 120 s: stable
        assertInstanceOf(RestartDecision.Restart.class, d);
        assertEquals(CircuitBreaker.State.CLOSED, b.state());
    }

    @Test
    void breakerGivesUpAfterMaxOpenings() {
        CircuitBreaker b = breaker(1);
        for (int i = 0; i < 3; i++) {
            b.decide(crash(T0), T0);
        }
        b.onRestart(T0.plusSeconds(30));
        Instant t = T0.plusSeconds(31);
        assertInstanceOf(RestartDecision.GiveUp.class, b.decide(crash(t), t));
    }

    // ---------------------------------------------------------------- factory and durations

    @Test
    void factoryCreatesEveryStrategyWithDefaults() {
        assertEquals("always:delay=1s", StrategyFactory.create("always").spec());
        assertEquals("on-failure:delay=1s", StrategyFactory.create("on-failure").spec());
        assertEquals("backoff:initial=1s,max=30s,multiplier=2,attempts=5,reset=30s",
                StrategyFactory.create("backoff").spec());
        assertEquals("circuit-breaker:threshold=3,window=1m,cooldown=30s,delay=1s,reset=30s,maxOpen=0",
                StrategyFactory.create("circuit-breaker").spec());
    }

    @Test
    void factoryParsesParametersAndRoundTripsSpec() {
        RestartStrategy s = StrategyFactory.create("backoff:initial=500ms,max=10s,attempts=0");
        assertEquals("backoff:initial=500ms,max=10s,multiplier=2,attempts=0,reset=30s", s.spec());
        assertEquals(s.spec(), StrategyFactory.create(s.spec()).spec());
        CircuitBreaker b = (CircuitBreaker) StrategyFactory.create("circuit-breaker:threshold=2,cooldown=5s,maxOpen=2");
        assertEquals(StrategyFactory.create(b.spec()).spec(), b.spec());
    }

    @Test
    void factoryRejectsUnknownNamesAndParameters() {
        assertMessage("sometimes", "unknown restart strategy 'sometimes'");
        assertMessage("always:dealy=1s", "unknown parameter 'dealy'");
        assertMessage("backoff:attempts=many", "bad number");
        assertMessage("backoff:initial=fast", "bad duration");
        assertMessage("always:delay", "bad parameter");
        assertMessage(" ", "missing");
    }

    @Test
    void durationsParseAndFormat() {
        assertEquals(Duration.ofMillis(500), Durations.parse("500ms"));
        assertEquals(Duration.ofMillis(1500), Durations.parse("1.5s"));
        assertEquals(Duration.ofSeconds(3), Durations.parse("3"));
        assertEquals(Duration.ofMinutes(2), Durations.parse("2m"));
        assertEquals("1.5s", Durations.format(Duration.ofMillis(1500)));
        assertEquals("1m30s", Durations.format(Duration.ofSeconds(90)));
        assertThrows(IllegalArgumentException.class, () -> Durations.parse("-1s"));
    }

    private static void assertMessage(String spec, String expected) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> StrategyFactory.create(spec));
        assertTrue(e.getMessage().contains(expected), spec + " gave: " + e.getMessage());
    }
}
