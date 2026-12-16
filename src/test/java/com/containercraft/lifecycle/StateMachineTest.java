package com.containercraft.lifecycle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.List;

import static com.containercraft.lifecycle.LifecycleState.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateMachineTest {

    private static final Instant T = Instant.parse("2026-12-09T10:00:00Z");

    @Test
    void startsInPending() {
        assertEquals(PENDING, new StateMachine().current());
    }

    @Test
    void followsTheSpecHappyPathAndRecoveryPath() {
        StateMachine sm = new StateMachine();
        for (LifecycleState s : List.of(STARTING, RUNNING, FAILED, BACKOFF, RESTARTING, RUNNING)) {
            sm.transitionTo(s, T, "test");
        }
        assertEquals(RUNNING, sm.current());
        assertEquals(6, sm.history().size());
        assertEquals(new StateChange(PENDING, STARTING, T, "test"), sm.history().get(0));
    }

    @Test
    void rejectsIllegalTransitionAndKeepsState() {
        StateMachine sm = new StateMachine();
        IllegalTransitionException e =
                assertThrows(IllegalTransitionException.class, () -> sm.transitionTo(RUNNING, T, "skip"));
        assertEquals("illegal lifecycle transition PENDING -> RUNNING", e.getMessage());
        assertEquals(PENDING, sm.current());
        assertTrue(sm.history().isEmpty());
    }

    @Test
    void manuallyStoppedInstanceCannotBeRestartedAutomatically() {
        StateMachine sm = new StateMachine();
        sm.transitionTo(STARTING, T, "deploy");
        sm.transitionTo(RUNNING, T, "started");
        sm.transitionTo(STOPPING, T, "manual stop");
        sm.transitionTo(STOPPED, T, "manual stop");
        // The automatic recovery path (BACKOFF / RESTARTING) is not reachable from STOPPED ...
        assertFalse(sm.canTransitionTo(BACKOFF));
        assertFalse(sm.canTransitionTo(RESTARTING));
        assertThrows(IllegalTransitionException.class, () -> sm.transitionTo(RESTARTING, T, "auto"));
        // ... only an explicit start by the user is.
        assertTrue(sm.canTransitionTo(STARTING));
    }

    @Test
    void stoppingCanOnlyEndInStopped() {
        assertEquals(java.util.Set.of(STOPPED), StateMachine.allowedFrom(STOPPING));
    }

    @Test
    void failedAndExitedAreDistinct() {
        StateMachine a = new StateMachine(RUNNING);
        a.transitionTo(EXITED, T, "exit code 0");
        StateMachine b = new StateMachine(RUNNING);
        b.transitionTo(FAILED, T, "exit code 3");
        assertEquals(EXITED, a.current());
        assertEquals(FAILED, b.current());
    }

    @ParameterizedTest
    @EnumSource(LifecycleState.class)
    void noStateTransitionsToItself(LifecycleState s) {
        assertFalse(StateMachine.isAllowed(s, s), s + " -> " + s + " should not be allowed");
    }

    @ParameterizedTest
    @EnumSource(LifecycleState.class)
    void everyStateCanReachStopped(LifecycleState s) {
        // From any state, either STOPPED or STOPPING (which leads to STOPPED) is one step away,
        // so the user can always stop an instance.
        if (s != STOPPED) {
            assertTrue(StateMachine.isAllowed(s, STOPPED) || StateMachine.isAllowed(s, STOPPING),
                    "cannot stop from " + s);
        }
    }

    @Test
    void historyIsBounded() {
        StateMachine sm = new StateMachine(STOPPED);
        for (int i = 0; i < 40; i++) {
            sm.transitionTo(STARTING, T, "start");
            sm.transitionTo(STOPPING, T, "stop");
            sm.transitionTo(STOPPED, T, "stop");
        }
        assertEquals(50, sm.history().size());
    }
}
