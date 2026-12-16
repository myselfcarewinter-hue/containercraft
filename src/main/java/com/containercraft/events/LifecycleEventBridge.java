package com.containercraft.events;

import com.containercraft.lifecycle.LifecycleState;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.ProcessInstance;
import com.containercraft.process.InstanceListener;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns lifecycle changes of instances into {@link DomainEvent}s (Adapter between the Phase 2
 * {@link InstanceListener} and the Phase 6 event system).
 *
 * <p><b>True order:</b> listeners may be notified out of order (Phase 5 finding: a process that dies
 * at once reports FAILED before its RUNNING notification). The bridge therefore does not convert the
 * change it is handed; it reads the instance's own history (true order) and publishes every change
 * after the last one it published for that instance. Each change becomes exactly one event, and the
 * events of one instance appear in the log in the order they happened.
 *
 * <p>Data recorded per event: {@code from}, {@code to}, {@code reason}; plus {@code exitCode}
 * (taken from the standard "exit code N" reason text written by the ProcessManager),
 * {@code pid} and {@code readyAt} for RUNNING events, and {@code node} in the simulation.
 *
 * <p>Thread-safe: {@code synchronized}. Lock order: bridge, then an instance (to read history), then
 * released; then the publisher and the log. Nothing takes these locks in the opposite order.
 */
public final class LifecycleEventBridge implements InstanceListener {

    private static final Pattern EXIT_CODE = Pattern.compile("exit code (-?\\d+)");

    private final EventPublisher publisher;
    private final Supplier<String> ids;
    private final Function<String, String> nodeOf;
    private volatile String experiment;
    private final Map<String, StateChange> lastPublished = new HashMap<>();

    /**
     * @param ids    event id source (UUIDs in real mode, a counter in the simulation)
     * @param nodeOf instance id to node id, or to null (real mode: always null)
     */
    public LifecycleEventBridge(EventPublisher publisher, Supplier<String> ids, Function<String, String> nodeOf) {
        this.publisher = Objects.requireNonNull(publisher);
        this.ids = Objects.requireNonNull(ids);
        this.nodeOf = Objects.requireNonNull(nodeOf);
    }

    /** Experiment id to attach to the following events (null for none). */
    public void setExperiment(String experiment) {
        this.experiment = experiment;
    }

    @Override
    public synchronized void onStateChanged(ProcessInstance inst, StateChange change) {
        List<StateChange> history = inst.history();
        int from = indexAfter(history, lastPublished.get(inst.instanceId()));
        for (int i = from; i < history.size(); i++) {
            StateChange c = history.get(i);
            publisher.publish(toEvent(inst, c));
            lastPublished.put(inst.instanceId(), c);
        }
    }

    /** Index of the first history entry after {@code last} (0 if nothing was published yet). */
    private static int indexAfter(List<StateChange> history, StateChange last) {
        if (last == null) {
            return 0;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i) == last) {
                return i + 1;
            }
        }
        // It dropped out of the capped history (50 entries): continue after its time.
        int i = 0;
        while (i < history.size() && !history.get(i).at().isAfter(last.at())) {
            i++;
        }
        return i;
    }

    private DomainEvent toEvent(ProcessInstance inst, StateChange c) {
        Map<String, String> data = new HashMap<>();
        data.put("from", c.from().name());
        data.put("to", c.to().name());
        data.put("reason", c.reason());
        Matcher m = EXIT_CODE.matcher(c.reason());
        if ((c.to() == LifecycleState.FAILED || c.to() == LifecycleState.EXITED) && m.find()) {
            data.put("exitCode", m.group(1));
        }
        if (c.to() == LifecycleState.RUNNING && c.from() != LifecycleState.UNHEALTHY) {
            // Only trust the handle if it already existed at this change (not a newer run's).
            inst.handle().filter(h -> !h.startedAt().isAfter(c.at())).ifPresent(h -> {
                data.put("readyAt", h.readyAt().toString());
                h.pid().ifPresent(p -> data.put("pid", Long.toString(p)));
            });
            String node = nodeOf.apply(inst.instanceId());
            if (node != null) {
                data.put("node", node);
            }
        }
        return new DomainEvent(ids.get(), EventType.forTransition(c.from(), c.to()), c.at(),
                inst.workloadName(), inst.instanceId(), experiment, data);
    }

    /** Convenience for workload-level and chaos events, with the current experiment id. */
    public DomainEvent event(EventType type, Instant at, String workload, String instanceId, Map<String, String> data) {
        return new DomainEvent(ids.get(), type, at, workload, instanceId, experiment, data);
    }
}
