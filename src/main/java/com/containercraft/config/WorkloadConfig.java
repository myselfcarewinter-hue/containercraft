package com.containercraft.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Immutable description of <em>what</em> to run. It says nothing about <em>how</em> it is run
 * (real OS process or simulation) — that is the job of a {@code WorkloadRunner}. This split is
 * the Docker-inspired "configuration vs execution mechanism" separation from the spec.
 *
 * <p>Instances are created only through {@link Builder} (Builder pattern), which validates every
 * field and reports all errors together.
 *
 * <p>Thread-safety: immutable, therefore safe to share between threads.
 */
public final class WorkloadConfig {

    /** DNS-label style names, like Kubernetes: lowercase letters, digits and '-', max 63 chars. */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$");

    public static final Duration DEFAULT_STOP_GRACE = Duration.ofSeconds(5);

    private final String name;
    private final List<String> command;
    private final Path workingDirectory;          // may be null -> inherit ContainerCraft's cwd
    private final Map<String, String> environment;
    private final int desiredInstances;
    private final ResourceConfig resources;
    private final String restartStrategy;         // turned into a RestartStrategy by StrategyFactory (Phase 3)
    private final Duration stopGracePeriod;
    private final HealthCheckConfig healthCheck;  // Phase 3

    private WorkloadConfig(Builder b) {
        this.name = b.name;
        this.command = List.copyOf(b.command);
        this.workingDirectory = b.workingDirectory;
        this.environment = Map.copyOf(b.environment);
        this.desiredInstances = b.desiredInstances;
        this.resources = b.resources;
        this.restartStrategy = b.restartStrategy;
        this.stopGracePeriod = b.stopGracePeriod;
        this.healthCheck = b.healthCheck;
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    /** Returns a builder pre-filled with this config's values, for making modified copies. */
    public Builder toBuilder() {
        Builder b = new Builder(name)
                .command(command)
                .desiredInstances(desiredInstances)
                .resources(resources)
                .restartStrategy(restartStrategy)
                .stopGracePeriod(stopGracePeriod)
                .healthCheck(healthCheck);
        b.environment.putAll(environment);
        b.workingDirectory = workingDirectory;
        return b;
    }

    public String name()                     { return name; }
    public List<String> command()            { return command; }
    public Optional<Path> workingDirectory() { return Optional.ofNullable(workingDirectory); }
    public Map<String, String> environment() { return environment; }
    public int desiredInstances()            { return desiredInstances; }
    public ResourceConfig resources()        { return resources; }
    public String restartStrategy()          { return restartStrategy; }
    public Duration stopGracePeriod()        { return stopGracePeriod; }
    public HealthCheckConfig healthCheck()   { return healthCheck; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof WorkloadConfig that)) return false;
        return desiredInstances == that.desiredInstances
                && name.equals(that.name)
                && command.equals(that.command)
                && Objects.equals(workingDirectory, that.workingDirectory)
                && environment.equals(that.environment)
                && resources.equals(that.resources)
                && restartStrategy.equals(that.restartStrategy)
                && stopGracePeriod.equals(that.stopGracePeriod)
                && healthCheck.equals(that.healthCheck);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, command, workingDirectory, environment, desiredInstances,
                resources, restartStrategy, stopGracePeriod, healthCheck);
    }

    @Override
    public String toString() {
        return "WorkloadConfig{name=" + name + ", command=" + command
                + ", instances=" + desiredInstances + ", strategy=" + restartStrategy + "}";
    }

    /** Mutable, single-threaded builder. Call {@link #build()} to validate and freeze. */
    public static final class Builder {
        private final String name;
        private final List<String> command = new ArrayList<>();
        private Path workingDirectory;
        private final Map<String, String> environment = new LinkedHashMap<>();
        private int desiredInstances = 1;
        private ResourceConfig resources = ResourceConfig.DEFAULT;
        private String restartStrategy = "always";
        private Duration stopGracePeriod = DEFAULT_STOP_GRACE;
        private HealthCheckConfig healthCheck = HealthCheckConfig.ALIVE;

        private Builder(String name) {
            this.name = name;
        }

        public Builder command(String... parts) {
            return command(List.of(parts));
        }

        public Builder command(List<String> parts) {
            command.clear();
            command.addAll(parts);
            return this;
        }

        public Builder workingDirectory(Path dir) {
            this.workingDirectory = dir;
            return this;
        }

        public Builder env(String key, String value) {
            environment.put(key, value);
            return this;
        }

        public Builder desiredInstances(int n) {
            this.desiredInstances = n;
            return this;
        }

        public Builder resources(ResourceConfig r) {
            this.resources = r;
            return this;
        }

        public Builder restartStrategy(String strategy) {
            this.restartStrategy = strategy;
            return this;
        }

        public Builder stopGracePeriod(Duration grace) {
            this.stopGracePeriod = grace;
            return this;
        }

        public Builder healthCheck(HealthCheckConfig check) {
            this.healthCheck = check;
            return this;
        }

        /**
         * Validates all fields and returns an immutable config.
         *
         * @throws ConfigValidationException listing every problem found
         */
        public WorkloadConfig build() {
            List<String> errors = new ArrayList<>();
            if (name == null || !NAME_PATTERN.matcher(name).matches()) {
                errors.add("name must match " + NAME_PATTERN.pattern() + " (got '" + name + "')");
            }
            if (command.isEmpty()) {
                errors.add("command must not be empty");
            } else if (command.stream().anyMatch(s -> s == null || s.isBlank())) {
                errors.add("command parts must not be null or blank");
            }
            if (desiredInstances < 0) {
                errors.add("desiredInstances must be >= 0 (got " + desiredInstances + ")");
            }
            if (resources == null) {
                errors.add("resources must not be null");
            }
            if (restartStrategy == null || restartStrategy.isBlank()) {
                errors.add("restartStrategy must not be blank");
            }
            if (stopGracePeriod == null || stopGracePeriod.isNegative()) {
                errors.add("stopGracePeriod must be zero or positive");
            }
            if (healthCheck == null) {
                errors.add("healthCheck must not be null");
            }
            environment.forEach((k, v) -> {
                if (k == null || k.isBlank() || v == null) {
                    errors.add("environment entries need a non-blank key and non-null value");
                }
            });
            if (!errors.isEmpty()) {
                throw new ConfigValidationException(errors);
            }
            return new WorkloadConfig(this);
        }
    }
}
