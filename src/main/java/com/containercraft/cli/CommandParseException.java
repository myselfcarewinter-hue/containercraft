package com.containercraft.cli;

/** A shell line that could not be understood. The message is shown to the user as-is. */
public class CommandParseException extends Exception {

    private static final long serialVersionUID = 1L;

    public CommandParseException(String message) {
        super(message);
    }
}
