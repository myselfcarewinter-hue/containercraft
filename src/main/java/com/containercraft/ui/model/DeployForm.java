package com.containercraft.ui.model;

import com.containercraft.cli.CommandParseException;
import com.containercraft.cli.CommandParser;
import com.containercraft.config.HealthCheckConfig;
import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.control.OrchestrationService;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The fields of the "Deploy workload" form as plain text, and their validation. Turns them into a
 * {@link WorkloadConfig} with the same rules as the shell's {@code deploy} command (the config and the
 * strategy validate themselves; this class adds per-field messages). Pure: unit-tested without JavaFX.
 *
 * @param name       workload name (lower-case letters, digits, '-')
 * @param command    the program and its arguments, quoted like in the shell
 * @param workingDir optional working directory; blank for the current one
 * @param instances  desired instances
 * @param strategy   restart strategy text, e.g. {@code backoff:initial=1s,max=30s}
 * @param healthPort blank for "process alive", or a TCP port number
 * @param env        one {@code KEY=VALUE} per line; blank lines ignored
 * @param cpu        simulated CPU estimate in millicores (not enforced)
 * @param memory     simulated memory estimate in MB (not enforced)
 */
public record DeployForm(String name, String command, String workingDir, String instances, String strategy,
                         String healthPort, String env, String cpu, String memory) {

    /** Field keys used in {@link Result#errors()}. */
    public static final String NAME = "name", COMMAND = "command", DIR = "dir", INSTANCES = "instances",
            STRATEGY = "strategy", HEALTH = "health", ENV = "env", CPU = "cpu", MEMORY = "memory", FORM = "form";

    /** Either a config, or one message per invalid field (in form order). */
    public record Result(Optional<WorkloadConfig> config, Map<String, String> errors) {
        public boolean ok() {
            return config.isPresent();
        }
    }

    /**
     * Validates every field.
     *
     * @param taken names of workloads that already exist
     */
    public Result validate(Set<String> taken) {
        Map<String, String> errors = new LinkedHashMap<>();
        String n = name.trim();
        if (n.isEmpty()) {
            errors.put(NAME, "Give the workload a name.");
        } else if (!n.matches("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")) {
            errors.put(NAME, "Use lower-case letters, digits and '-' (not at the start or end), at most 63 characters.");
        } else if (taken.contains(n)) {
            errors.put(NAME, "A workload named '" + n + "' already exists.");
        }

        List<String> cmd = List.of();
        try {
            cmd = CommandParser.tokenize(command.trim());
            if (cmd.isEmpty()) {
                errors.put(COMMAND, "Enter the program to run, e.g. python app.py");
            }
        } catch (CommandParseException e) {
            errors.put(COMMAND, "Quotes do not match: " + e.getMessage() + ".");
        }

        Path dir = null;
        if (!workingDir.isBlank()) {
            try {
                dir = Path.of(workingDir.trim());
                if (!Files.isDirectory(dir)) {
                    errors.put(DIR, "This folder does not exist.");
                }
            } catch (InvalidPathException e) {
                errors.put(DIR, "Not a valid folder path.");
            }
        }

        int count = number(instances, INSTANCES, 0, 50, "Instances", errors);
        int c = number(cpu, CPU, 1, 64_000, "CPU", errors);
        int m = number(memory, MEMORY, 1, 1_048_576, "Memory", errors);

        HealthCheckConfig health = HealthCheckConfig.ALIVE;
        if (!healthPort.isBlank()) {
            int port = number(healthPort, HEALTH, 1, 65_535, "Port", errors);
            if (port > 0) {
                health = HealthCheckConfig.tcp(port);
            }
        }

        Map<String, String> envVars = new LinkedHashMap<>();
        int line = 0;
        for (String raw : env.split("\\R")) {
            line++;
            String l = raw.trim();
            if (l.isEmpty()) {
                continue;
            }
            int eq = l.indexOf('=');
            if (eq <= 0) {
                errors.put(ENV, "Line " + line + " is not KEY=VALUE.");
                break;
            }
            envVars.put(l.substring(0, eq).trim(), l.substring(eq + 1));
        }

        String strat = strategy.trim();
        if (strat.isEmpty()) {
            errors.put(STRATEGY, "Choose a restart strategy.");
        }

        if (!errors.isEmpty()) {
            return new Result(Optional.empty(), errors);
        }
        try {
            WorkloadConfig.Builder b = WorkloadConfig.builder(n).command(cmd).desiredInstances(count)
                    .resources(new ResourceConfig(c, m)).restartStrategy(strat).healthCheck(health);
            if (dir != null) {
                b.workingDirectory(dir);
            }
            envVars.forEach(b::env);
            WorkloadConfig config = b.build();
            try {
                OrchestrationService.validate(config);
            } catch (IllegalArgumentException e) {
                errors.put(STRATEGY, capitalize(e.getMessage()));
                return new Result(Optional.empty(), errors);
            }
            return new Result(Optional.of(config), Map.of());
        } catch (IllegalArgumentException e) {
            errors.put(FORM, capitalize(e.getMessage()));
            return new Result(Optional.empty(), errors);
        }
    }

    private static int number(String text, String key, int min, int max, String label, Map<String, String> errors) {
        try {
            int v = Integer.parseInt(text.trim());
            if (v < min || v > max) {
                errors.put(key, label + " must be between " + min + " and " + max + ".");
                return -1;
            }
            return v;
        } catch (NumberFormatException e) {
            errors.put(key, label + " must be a whole number.");
            return -1;
        }
    }

    private static String capitalize(String s) {
        return s == null || s.isEmpty() ? "Invalid input." : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
