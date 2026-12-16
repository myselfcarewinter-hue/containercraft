package com.containercraft.control;

import com.containercraft.config.WorkloadConfig;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.InstanceView;

import java.util.List;

/**
 * Read-only snapshot of a workload and its instances, returned to the CLI by
 * {@link OrchestrationService}.
 *
 * @param stopped true if the user stopped the workload (it is then never started automatically)
 */
public record WorkloadView(WorkloadConfig config, boolean stopped, List<InstanceView> instances) {

    public String name() {
        return config.name();
    }

    public long running() {
        return instances.stream().filter(i -> i.state() == LifecycleState.RUNNING).count();
    }
}
