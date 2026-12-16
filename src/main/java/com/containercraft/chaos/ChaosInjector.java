package com.containercraft.chaos;

import com.containercraft.config.ResourceConfig;
import com.containercraft.events.EventType;
import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.model.ProcessInstance;
import com.containercraft.model.WorkerNode;
import com.containercraft.model.Workload;
import com.containercraft.simulation.Simulation;
import com.containercraft.simulation.SimulationEngine;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SplittableRandom;

/**
 * Injects controlled failures into a {@link Simulation} (spec Module G).
 *
 * <p>Each {@link FailureScenario} becomes one or more events in the simulation's
 * {@link SimulationEngine}, at virtual times measured from the simulation start. When an event fires
 * the injector acts through the same paths a real failure takes:
 * <ul>
 *   <li>crashes use {@link Simulation#kill}, i.e. {@code ProcessManager.kill}: the instance becomes
 *       FAILED with the reason "chaos: ..." and the <b>restart strategy decides what happens next</b>;</li>
 *   <li>startup delays change the simulated runner, so only <em>new</em> runs start slower;</li>
 *   <li>resource spikes and node overloads raise the estimated usage on nodes; if memory goes over
 *       capacity the simulated out-of-memory rule ends instances.</li>
 * </ul>
 * Every action is recorded as a {@link ChaosInjection} (with its time), including attempts that
 * found nothing to do.
 *
 * <h2>Safety (spec)</h2>
 * The injector works only on a Simulation, so it cannot touch an operating-system process at all.
 * Real-process chaos is limited to one shell command that crashes one instance ContainerCraft
 * launched itself and needs {@code --confirm} (see {@code OrchestrationService.chaosCrash}).
 *
 * <h2>Fair comparisons</h2>
 * Random crashes draw from a generator seeded with (seed, tick number, instance id). So the same
 * instance at the same tick gets the same draw under every restart strategy, as long as it is
 * running in both; the failures depend on the experiment, not on the strategy (decision 8).
 *
 * <p>Single-threaded, like the simulation.
 */
public final class ChaosInjector {

    private final Simulation sim;
    private final long seed;
    private final List<ChaosInjection> injections = new ArrayList<>();

    public ChaosInjector(Simulation sim, long seed) {
        this.sim = Objects.requireNonNull(sim);
        this.seed = seed;
    }

    /** Schedules every scenario of the experiment. Deploy the workloads first. */
    public void scheduleAll(ChaosExperiment experiment) {
        experiment.scenarios().forEach(this::schedule);
    }

    /**
     * Schedules one scenario.
     *
     * @throws IllegalArgumentException if its target workload, instance or node does not exist
     */
    public void schedule(FailureScenario scenario) {
        switch (scenario) {
            case FailureScenario.ProcessCrash s -> {
                checkTarget(s.target());
                at(s.at(), () -> crashOneOf(s.type(), s.target()));
            }
            case FailureScenario.RandomCrash s -> {
                s.target().ifPresent(this::checkTarget);
                at(s.from(), () -> randomTick(s, 0));
            }
            case FailureScenario.StartupDelay s -> {
                Workload w = sim.registry().find(s.target()).orElseThrow(() -> new IllegalArgumentException(
                        "startup-delay needs a workload name as target, '" + s.target() + "' is not one"));
                at(s.from(), () -> {
                    sim.runner().setExtraStartup(w.name(), s.extra());
                    record(s.type(), w.name(), "new runs need " + fmt(s.extra()) + " more to become ready");
                });
                at(s.until(), () -> {
                    sim.runner().setExtraStartup(w.name(), Duration.ZERO);
                    record(s.type(), w.name(), "startup delay removed");
                });
            }
            case FailureScenario.ResourceSpike s -> {
                checkTarget(s.target());
                at(s.at(), () -> spike(s));
            }
            case FailureScenario.NodeOverload s -> {
                WorkerNode node = sim.cluster().node(s.node()).orElseThrow(() ->
                        new IllegalArgumentException("unknown node '" + s.node() + "'"));
                at(s.at(), () -> {
                    node.setBackgroundLoad(s.extraCpu(), s.extraMemoryMb());
                    record(s.type(), node.id(), "background load cpu +" + s.extraCpu() + "m, mem +"
                            + s.extraMemoryMb() + "MB -> " + node);
                    oom(s.type());
                });
                at(s.at().plus(s.length()), () -> {
                    node.setBackgroundLoad(0, 0);
                    record(s.type(), node.id(), "background load removed");
                });
            }
            case FailureScenario.RepeatedFailure s -> {
                checkTarget(s.target());
                String instanceId = targets(s.target()).get(0).instanceId();   // one fixed instance
                at(s.at(), () -> repeatTick(s, instanceId, 0));
            }
        }
    }

    /** Everything the injector did so far, oldest first. Read-only. */
    public List<ChaosInjection> injections() {
        return Collections.unmodifiableList(injections);
    }

    // ------------------------------------------------------------------ scenario actions

    private void crashOneOf(String type, String target) {
        Optional<ProcessInstance> victim = targets(target).stream().filter(ChaosInjector::isRunning).findFirst();
        if (victim.isEmpty()) {
            record(type, target, "no running instance, nothing done");
            return;
        }
        String id = victim.get().instanceId();
        record(type, id, sim.kill(id, "chaos: " + type) ? "killed" : "could not kill (no live run)");
    }

    private void randomTick(FailureScenario.RandomCrash s, long tick) {
        List<ProcessInstance> candidates = s.target().map(this::targets).orElseGet(this::allInstances);
        for (ProcessInstance i : candidates) {
            if (!isRunning(i)) {
                continue;
            }
            SplittableRandom rng = new SplittableRandom(drawSeed(seed, tick, i.instanceId()));
            if (rng.nextDouble() < s.probability()) {
                if (sim.kill(i.instanceId(), "chaos: random-crash")) {
                    record(s.type(), i.instanceId(), "killed (p=" + s.probability() + ", tick " + tick + ")");
                }
            }
        }
        Duration next = s.from().plus(s.every().multipliedBy(tick + 1));
        if (s.until().map(u -> next.compareTo(u) < 0).orElse(true)) {
            at(next, () -> randomTick(s, tick + 1));
        }
    }

    private void spike(FailureScenario.ResourceSpike s) {
        List<String> spiked = new ArrayList<>();
        for (ProcessInstance i : targets(s.target())) {
            if (!isRunning(i)) {
                continue;
            }
            Optional<WorkerNode> node = sim.cluster().nodeOf(i.instanceId());
            if (node.isEmpty()) {
                continue;
            }
            ResourceConfig req = node.get().assigned().get(i.instanceId());
            int cpu = (int) Math.round(req.cpuMillicores() * (s.cpuFactor() - 1));
            int mem = (int) Math.round(req.memoryMb() * (s.memoryFactor() - 1));
            node.get().setExtraUsage(i.instanceId(), cpu, mem);
            spiked.add(i.instanceId());
            record(s.type(), i.instanceId(), "usage +" + cpu + "m cpu, +" + mem + "MB mem on " + node.get());
        }
        if (spiked.isEmpty()) {
            record(s.type(), s.target(), "no running instance, nothing done");
        }
        oom(s.type());
        at(s.at().plus(s.length()), () -> {
            for (String id : spiked) {
                sim.cluster().nodeOf(id).ifPresent(n -> n.clearExtraUsage(id));
            }
            record(s.type(), s.target(), "spike over");
        });
    }

    private void repeatTick(FailureScenario.RepeatedFailure s, String instanceId, int done) {
        int count = done;
        ProcessInstance inst = sim.instance(instanceId).orElse(null);
        if (inst != null && isRunning(inst) && sim.kill(instanceId, "chaos: repeated-failure " + (count + 1) + "/" + s.times())) {
            count++;
            record(s.type(), instanceId, "killed " + count + "/" + s.times());
        }
        if (count < s.times() && inst != null) {
            int c = count;
            at(elapsed().plus(s.every()), () -> repeatTick(s, instanceId, c));
        }
    }

    private void oom(String why) {
        for (String id : sim.enforceMemoryLimits(why)) {
            record(why, id, "oom-killed (simulated): node memory over capacity");
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Instances of a workload (by name) or the one instance with this id; sorted by id. */
    private List<ProcessInstance> targets(String target) {
        Optional<Workload> w = sim.registry().find(target);
        if (w.isPresent()) {
            return w.get().instances();
        }
        return sim.instance(target).map(List::of).orElse(List.of());
    }

    private List<ProcessInstance> allInstances() {
        List<ProcessInstance> all = new ArrayList<>();
        sim.registry().all().forEach(w -> all.addAll(w.instances()));
        return all;
    }

    private void checkTarget(String target) {
        if (targets(target).isEmpty()) {
            throw new IllegalArgumentException("unknown target '" + target + "' (use a deployed workload name or instance id)");
        }
    }

    private static boolean isRunning(ProcessInstance i) {
        return i.state() == LifecycleState.RUNNING;
    }

    private void at(Duration sinceStart, Runnable action) {
        Instant when = Simulation.START.plus(sinceStart);
        sim.engine().scheduleAt(when, action);
    }

    private Duration elapsed() {
        return Duration.between(Simulation.START, sim.clock().now());
    }

    private void record(String type, String target, String detail) {
        injections.add(new ChaosInjection(elapsed(), type, target, detail));
        // Phase 6: every injection is also an event. Node-level actions use the workload "*".
        String workload = sim.instance(target).map(ProcessInstance::workloadName)
                .orElse(sim.registry().find(target).isPresent() ? target : "*");
        String instance = sim.instance(target).isPresent() ? target : null;
        EventType eventType = switch (type) {
            case "resource-spike" -> EventType.RESOURCE_SPIKE;
            case "node-overload" -> instance == null ? EventType.NODE_OVERLOADED : EventType.CHAOS_INJECTED;
            default -> EventType.CHAOS_INJECTED;
        };
        Map<String, String> data = new HashMap<>();
        data.put("scenario", type);
        data.put("target", target);
        data.put("detail", detail);
        sim.publish(eventType, workload, instance, data);
    }

    /** Mixes seed, tick and instance id into one seed (same inputs, same draw, on every JVM). */
    static long drawSeed(long seed, long tick, String instanceId) {
        long h = (seed ^ 0x5DEECE66DL) * 0x9E3779B97F4A7C15L;
        h = (h ^ tick) * 0xBF58476D1CE4E5B9L;
        h = (h ^ instanceId.hashCode()) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    private static String fmt(Duration d) {
        return com.containercraft.util.Durations.format(d);
    }
}
