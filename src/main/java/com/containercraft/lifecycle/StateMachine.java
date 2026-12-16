package com.containercraft.lifecycle;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.containercraft.lifecycle.LifecycleState.*;

/**
 * Validates lifecycle transitions with an {@link EnumMap} transition table (decision 4 in CLAUDE.md).
 *
 * <p><b>Why not one class per state (classic State pattern)?</b> The states carry no behaviour of
 * their own; they only restrict which state may follow. Eleven nearly empty classes would hide the
 * one thing that matters, the table, across eleven files. The spec allows this choice: "do not
 * create unnecessary classes simply to demonstrate a pattern".
 *
 * <p><b>Two ways back to life:</b>
 * <ul>
 *   <li>{@code STARTING} is used for a start the <em>user</em> asked for (deploy, start, restart).
 *       It is allowed from PENDING, STOPPED, FAILED, EXITED and CRASH_LOOP.</li>
 *   <li>{@code BACKOFF -> RESTARTING} is the <em>automatic</em> path used by RecoveryManager in
 *       Phase 3. STOPPED has no edge into BACKOFF or RESTARTING, so the table itself guarantees that
 *       a manually stopped instance is never restarted automatically (spec constraint 9).</li>
 * </ul>
 *
 * <p>Thread-safety: all methods are synchronized. One state machine belongs to one instance.
 */
public final class StateMachine {

    private static final Map<LifecycleState, Set<LifecycleState>> TRANSITIONS = new EnumMap<>(LifecycleState.class);
    private static final int HISTORY_LIMIT = 50;

    static {
        TRANSITIONS.put(PENDING,    EnumSet.of(STARTING, STOPPED));
        TRANSITIONS.put(STARTING,   EnumSet.of(RUNNING, FAILED, EXITED, STOPPING));
        TRANSITIONS.put(RUNNING,    EnumSet.of(UNHEALTHY, FAILED, EXITED, STOPPING));
        TRANSITIONS.put(UNHEALTHY,  EnumSet.of(RUNNING, FAILED, EXITED, STOPPING));
        TRANSITIONS.put(FAILED,     EnumSet.of(BACKOFF, CRASH_LOOP, STARTING, STOPPED));
        TRANSITIONS.put(EXITED,     EnumSet.of(BACKOFF, CRASH_LOOP, STARTING, STOPPED));
        TRANSITIONS.put(BACKOFF,    EnumSet.of(RESTARTING, STOPPED));
        TRANSITIONS.put(RESTARTING, EnumSet.of(RUNNING, FAILED, EXITED, STOPPING));
        TRANSITIONS.put(CRASH_LOOP, EnumSet.of(RESTARTING, STARTING, STOPPED));
        TRANSITIONS.put(STOPPING,   EnumSet.of(STOPPED));
        TRANSITIONS.put(STOPPED,    EnumSet.of(STARTING));
        for (LifecycleState s : LifecycleState.values()) {
            if (!TRANSITIONS.containsKey(s)) {
                throw new ExceptionInInitializerError("no transitions defined for " + s);
            }
        }
    }

    private LifecycleState current;
    private final Deque<StateChange> history = new ArrayDeque<>();

    /** A new state machine starts in PENDING. */
    public StateMachine() {
        this(PENDING);
    }

    /** Starts in a given state (used when rebuilding saved state). */
    public StateMachine(LifecycleState initial) {
        this.current = initial;
    }

    /** True if the table allows {@code from -> to}. */
    public static boolean isAllowed(LifecycleState from, LifecycleState to) {
        return TRANSITIONS.get(from).contains(to);
    }

    /** The states reachable in one step from {@code from}. */
    public static Set<LifecycleState> allowedFrom(LifecycleState from) {
        return Collections.unmodifiableSet(TRANSITIONS.get(from));
    }

    public synchronized LifecycleState current() {
        return current;
    }

    public synchronized boolean canTransitionTo(LifecycleState to) {
        return isAllowed(current, to);
    }

    /**
     * Moves to {@code to}.
     *
     * @return the recorded change
     * @throws IllegalTransitionException if the table does not allow it; the state is then unchanged
     */
    public synchronized StateChange transitionTo(LifecycleState to, Instant at, String reason) {
        if (!isAllowed(current, to)) {
            throw new IllegalTransitionException(current, to);
        }
        StateChange change = new StateChange(current, to, at, reason);
        current = to;
        history.addLast(change);
        if (history.size() > HISTORY_LIMIT) {
            history.removeFirst();
        }
        return change;
    }

    /** The most recent transitions (at most 50), oldest first. */
    public synchronized List<StateChange> history() {
        return List.copyOf(history);
    }
}
