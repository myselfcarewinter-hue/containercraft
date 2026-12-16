package com.containercraft.persistence;

/**
 * Another ContainerCraft (the shell or the desktop app, in this or another program) already supervises
 * this data directory. Two supervisors on one directory would both restart the same workloads and
 * overwrite each other's files, so the second one must not start.
 */
public class DataDirectoryInUseException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public DataDirectoryInUseException(String message) {
        super(message);
    }
}
