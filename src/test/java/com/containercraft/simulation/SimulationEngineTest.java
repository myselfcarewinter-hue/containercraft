package com.containercraft.simulation;

import com.containercraft.util.TaskScheduler;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SimulationEngineTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final VirtualClock clock = new VirtualClock(T0);
    private final SimulationEngine engine = new SimulationEngine(clock);

    @Test
    void eventsRunInTimeOrderAndTiesInSchedulingOrder() {
        List<String> order = new ArrayList<>();
        engine.schedule(Duration.ofSeconds(5), () -> order.add("b@5"));
        engine.schedule(Duration.ofSeconds(1), () -> order.add("a@1"));
        engine.schedule(Duration.ofSeconds(5), () -> order.add("c@5"));
        engine.schedule(Duration.ofSeconds(9), () -> order.add("d@9"));

        engine.runFor(Duration.ofSeconds(5));

        assertEquals(List.of("a@1", "b@5", "c@5"), order);
        assertEquals(T0.plusSeconds(5), clock.now());
        assertEquals(1, engine.pendingEvents());
        assertEquals(3, engine.processedEvents());
    }

    @Test
    void clockShowsEventTimeInsideActionAndEndTimeAfterwards() {
        List<Instant> seen = new ArrayList<>();
        engine.schedule(Duration.ofMillis(1500), () -> seen.add(clock.now()));
        engine.runFor(Duration.ofMinutes(1));
        assertEquals(List.of(T0.plusMillis(1500)), seen);
        assertEquals(T0.plusSeconds(60), clock.now());
        assertEquals(Duration.ofMinutes(1), clock.elapsed());
    }

    @Test
    void actionsCanScheduleMoreEventsInsideTheSameRun() {
        List<String> order = new ArrayList<>();
        engine.schedule(Duration.ofSeconds(1), () -> {
            order.add("first");
            engine.execute(() -> order.add("now"));                 // same virtual time
            engine.schedule(Duration.ofSeconds(2), () -> order.add("later"));
        });
        engine.runFor(Duration.ofSeconds(3));
        assertEquals(List.of("first", "now", "later"), order);
    }

    @Test
    void cancelledEventsDoNotRunAndCancellingTwiceIsHarmless() {
        List<String> order = new ArrayList<>();
        TaskScheduler.Cancellable c = engine.schedule(Duration.ofSeconds(1), () -> order.add("x"));
        assertEquals(1, engine.pendingEvents());
        c.cancel();
        c.cancel();
        assertEquals(0, engine.pendingEvents());
        engine.runFor(Duration.ofSeconds(2));
        assertTrue(order.isEmpty());
        assertEquals(0, engine.processedEvents());
    }

    @Test
    void repeatingTaskRunsEveryPeriodUntilCancelled() {
        List<Instant> runs = new ArrayList<>();
        TaskScheduler.Cancellable c = engine.scheduleRepeating(Duration.ofSeconds(5), () -> runs.add(clock.now()));
        engine.runFor(Duration.ofSeconds(16));
        assertEquals(List.of(T0.plusSeconds(5), T0.plusSeconds(10), T0.plusSeconds(15)), runs);
        c.cancel();
        engine.runFor(Duration.ofSeconds(30));
        assertEquals(3, runs.size());
        assertEquals(0, engine.pendingEvents());
    }

    @Test
    void repeatingTaskMayCancelItself() {
        List<Integer> runs = new ArrayList<>();
        TaskScheduler.Cancellable[] self = new TaskScheduler.Cancellable[1];
        self[0] = engine.scheduleRepeating(Duration.ofSeconds(1), () -> {
            runs.add(runs.size());
            if (runs.size() == 2) {
                self[0].cancel();
            }
        });
        engine.runFor(Duration.ofSeconds(10));
        assertEquals(2, runs.size());
    }

    @Test
    void scheduleAtThePastMeansNowAndTimeNeverGoesBackwards() {
        engine.runFor(Duration.ofSeconds(10));
        List<Instant> seen = new ArrayList<>();
        engine.scheduleAt(T0, () -> seen.add(clock.now()));
        engine.runFor(Duration.ZERO);
        assertEquals(List.of(T0.plusSeconds(10)), seen);
        assertThrows(IllegalArgumentException.class, () -> engine.runUntil(T0));
        assertThrows(IllegalArgumentException.class, () -> engine.scheduleRepeating(Duration.ZERO, () -> { }));
    }

    @Test
    void anHourOfVirtualTimeWithManyEventsTakesLittleRealTime() {
        int[] count = {0};
        engine.scheduleRepeating(Duration.ofMillis(10), () -> count[0]++);
        long t0 = System.nanoTime();
        engine.runFor(Duration.ofHours(1));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(360_000, count[0]);
        assertTrue(ms < 10_000, "took " + ms + " ms");
    }

    @Test
    void usingTheEngineFromAnotherThreadIsRejected() throws Exception {
        CompletableFuture<Throwable> f = CompletableFuture.supplyAsync(() -> {
            try {
                engine.schedule(Duration.ZERO, () -> { });
                return null;
            } catch (Throwable t) {
                return t;
            }
        });
        assertInstanceOf(IllegalStateException.class, f.get(10, TimeUnit.SECONDS));
    }
}
