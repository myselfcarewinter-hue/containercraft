package com.containercraft.config;

import java.util.List;

/**
 * Thrown when a {@link WorkloadConfig} is invalid. Carries <em>all</em> problems found,
 * not just the first one, so the CLI can show the user everything to fix at once.
 */
public class ConfigValidationException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    private final transient List<String> errors;

    public ConfigValidationException(List<String> errors) {
        super("Invalid workload configuration: " + String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }

    public List<String> errors() {
        return errors;
    }
}
