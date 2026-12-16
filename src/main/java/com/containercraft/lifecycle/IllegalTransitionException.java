package com.containercraft.lifecycle;

/** Thrown when code tries a lifecycle transition that the transition table does not allow. */
public class IllegalTransitionException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public IllegalTransitionException(LifecycleState from, LifecycleState to) {
        super("illegal lifecycle transition " + from + " -> " + to);
    }
}
