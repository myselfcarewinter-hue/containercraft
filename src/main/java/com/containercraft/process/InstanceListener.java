package com.containercraft.process;

import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.ProcessInstance;

/**
 * Observer of lifecycle changes (Observer pattern). Phase 2 uses it to save process records and to
 * print notifications in the shell; Phase 3 will use it to trigger recovery, and Phase 6 to write
 * events.
 *
 * <p>{@link ProcessManager} calls listeners <b>after releasing the instance lock</b>, so a listener
 * may safely read other instances without risking a lock-order deadlock.
 */
@FunctionalInterface
public interface InstanceListener {

    void onStateChanged(ProcessInstance instance, StateChange change);
}
