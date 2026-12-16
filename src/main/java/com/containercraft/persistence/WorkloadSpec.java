package com.containercraft.persistence;

import com.containercraft.config.HealthCheckConfig;
import com.containercraft.config.ResourceConfig;
import com.containercraft.config.WorkloadConfig;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * JSON form of one deployed workload's desired state. A plain record so Jackson can write and read
 * it; {@link WorkloadConfig} itself stays free of any file-format concerns (single responsibility).
 *
 * @param healthCheck {@code alive} or {@code tcp:PORT} (Phase 3); missing in Phase 2 files, which
 *                    then default to {@code alive}
 * @param stopped     true if the user stopped the workload; it then stays down after a restart of
 *                    ContainerCraft (spec constraint 9)
 */
public record WorkloadSpec(String name,
                           List<String> command,
                           String workingDirectory,
                           Map<String, String> environment,
                           int desiredInstances,
                           int cpuMillicores,
                           int memoryMb,
                           String restartStrategy,
                           long stopGraceMs,
                           String healthCheck,
                           boolean stopped) {

    public static WorkloadSpec from(WorkloadConfig c, boolean stopped) {
        return new WorkloadSpec(c.name(), c.command(),
                c.workingDirectory().map(Path::toString).orElse(null),
                c.environment(), c.desiredInstances(),
                c.resources().cpuMillicores(), c.resources().memoryMb(),
                c.restartStrategy(), c.stopGracePeriod().toMillis(), c.healthCheck().spec(), stopped);
    }

    /**
     * Rebuilds and re-validates the config. Saved files can be edited by hand, so they are checked
     * exactly like user input.
     *
     * @throws com.containercraft.config.ConfigValidationException if the stored data is invalid
     * @throws IllegalArgumentException if the resource numbers are invalid
     */
    public WorkloadConfig toConfig() {
        WorkloadConfig.Builder b = WorkloadConfig.builder(name)
                .command(command == null ? List.of() : command)
                .workingDirectory(workingDirectory == null ? null : Path.of(workingDirectory))
                .desiredInstances(desiredInstances)
                .resources(new ResourceConfig(cpuMillicores, memoryMb))
                .restartStrategy(restartStrategy)
                .stopGracePeriod(Duration.ofMillis(stopGraceMs))
                .healthCheck(HealthCheckConfig.parse(healthCheck));
        if (environment != null) {
            environment.forEach(b::env);
        }
        return b.build();
    }
}
