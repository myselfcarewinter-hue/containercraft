package com.containercraft.ui.model;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * The last few minutes of Dashboard numbers, one sample per refresh, for the trend lines and the
 * "instances up" chart. Only what this app itself observed since it opened the folder: nothing is
 * invented for the time before. Not thread-safe: used on the JavaFX thread only.
 */
public final class History {

    /** One refresh. */
    public record Sample(Instant at, int up, int desired, int problems, int restarts, Duration downtime) {
    }

    private final int capacity;
    private final Deque<Sample> samples = new ArrayDeque<>();

    /** @param capacity how many samples to keep (the oldest are dropped) */
    public History(int capacity) {
        if (capacity < 2) {
            throw new IllegalArgumentException("capacity must be at least 2");
        }
        this.capacity = capacity;
    }

    public void add(Instant at, FleetSummary s) {
        samples.addLast(new Sample(at, s.up(), s.desired(), s.problems(), s.restarts(), s.downtime()));
        while (samples.size() > capacity) {
            samples.removeFirst();
        }
    }

    public void clear() {
        samples.clear();
    }

    /** Oldest first. */
    public List<Sample> samples() {
        return new ArrayList<>(samples);
    }

    public boolean isEmpty() {
        return samples.isEmpty();
    }

    /**
     * Automatic restarts during the last {@code window}, from the newest sample back to the oldest
     * sample inside the window (0 if fewer than two samples).
     */
    public int restartsWithin(Duration window) {
        if (samples.size() < 2) {
            return 0;
        }
        Sample last = samples.peekLast();
        Instant from = last.at().minus(window);
        Sample base = null;
        for (Sample s : samples) {
            if (!s.at().isBefore(from)) {
                base = s;
                break;
            }
        }
        return base == null ? 0 : Math.max(0, last.restarts() - base.restarts());
    }
}
