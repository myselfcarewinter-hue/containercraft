package com.containercraft.events;

import java.io.IOException;

/**
 * The event log is damaged somewhere other than its last line, so it cannot be repaired by cutting
 * off an unfinished write. ContainerCraft refuses to continue rather than silently lose history;
 * the user must inspect or move the file.
 */
public class CorruptEventLogException extends IOException {

    private static final long serialVersionUID = 1L;

    public CorruptEventLogException(String message) {
        super(message);
    }
}
