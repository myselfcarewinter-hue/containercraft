package com.containercraft.ui;

import com.containercraft.control.OrchestrationService;
import com.containercraft.control.WorkloadView;

import java.util.function.Function;

/**
 * The user actions on a workload (start, stop, restart, scale, change strategy, remove), shared by
 * every screen. Each one asks for confirmation where something is stopped, then calls the service in
 * the background (never on the JavaFX thread), shows the outcome as a message and refreshes the live
 * data. Every action is a call of the same service method the shell uses.
 */
public final class WorkloadActions {

    private final AppContext ctx;

    public WorkloadActions(AppContext ctx) {
        this.ctx = ctx;
    }

    public void start(String name) {
        run("Starting " + name + "...", s -> s.start(name), v -> "Started " + name + ".");
    }

    public void stop(String name) {
        if (!Dialogs.confirm(ctx.stage(), "Stop workload", "Stop " + name + "?",
                "All its instances are stopped. It stays stopped, also after Container Craft restarts, until you "
                        + "start it again. A manual stop never counts as a failure.", "Stop", false)) {
            return;
        }
        run("Stopping " + name + "...", s -> s.stop(name), v -> "Stopped " + name + ".");
    }

    public void restart(String name) {
        if (!Dialogs.confirm(ctx.stage(), "Restart workload", "Restart " + name + "?",
                "Every instance is stopped and started again with a new process. Its restart strategy starts "
                        + "fresh.", "Restart", false)) {
            return;
        }
        run("Restarting " + name + "...", s -> s.restart(name), v -> "Restarted " + name + ".");
    }

    /** @param current the desired count now, to ask before scaling down */
    public void scale(String name, int current, int target) {
        if (target == current) {
            return;
        }
        if (target < current && !Dialogs.confirm(ctx.stage(), "Scale down", "Scale " + name + " from " + current
                + " to " + target + " instance" + (target == 1 ? "" : "s") + "?",
                "The highest-numbered instances are stopped and removed.", "Scale down", false)) {
            return;
        }
        run("Scaling " + name + " to " + target + "...", s -> s.scale(name, target),
                v -> name + " now wants " + target + " instance" + (target == 1 ? "" : "s") + ".");
    }

    public void setStrategy(String name, String strategy) {
        run("Changing the restart strategy of " + name + "...", s -> s.setStrategy(name, strategy.trim()),
                v -> name + " now uses " + v.config().restartStrategy() + " (from the next failure).");
    }

    public void remove(String name, int instances) {
        if (!Dialogs.confirm(ctx.stage(), "Remove workload", "Remove " + name + "?",
                "Its " + instances + " instance" + (instances == 1 ? " is" : "s are") + " stopped and the workload is "
                        + "forgotten. Its log files and the event log stay on disk.", "Remove", true)) {
            return;
        }
        ctx.jobs().run("Removing " + name + "...", p -> {
            service().remove(name);
            return Boolean.TRUE;
        }, ok -> {
            ctx.toasts().success("Removed " + name + ".");
            ctx.live().refreshNow();
        }, this::failed);
    }

    private void run(String title, Function<OrchestrationService, WorkloadView> action,
                     Function<WorkloadView, String> message) {
        ctx.jobs().run(title, p -> action.apply(service()), v -> {
            ctx.toasts().success(message.apply(v));
            ctx.live().refreshNow();
        }, this::failed);
    }

    private OrchestrationService service() {
        OrchestrationService s = ctx.connection().openService();
        if (s == null) {
            throw new IllegalStateException("no data folder is open");
        }
        return s;
    }

    private void failed(Throwable e) {
        String m = e.getMessage() == null ? e.toString() : e.getMessage();
        ctx.toasts().error(Character.toUpperCase(m.charAt(0)) + m.substring(1));
        ctx.live().refreshNow();
    }
}
