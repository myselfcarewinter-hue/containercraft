package com.containercraft.cli;

import com.containercraft.control.OrchestrationService;
import com.containercraft.control.WorkloadView;
import com.containercraft.lifecycle.StateChange;
import com.containercraft.model.InstanceView;
import com.containercraft.model.ProcessInstance;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * The interactive shell ({@code containercraft shell}, decision 1 / A1). One JVM stays alive, so
 * ContainerCraft keeps supervising processes between commands.
 *
 * <p>It reads one line at a time, parses it with {@link CommandParser}, and executes it by calling
 * {@link OrchestrationService}. It never touches registries or processes directly.
 *
 * <p>Lifecycle changes that happen in the background (for example a crash) are printed as they
 * happen, as lines starting with {@code [event]}.
 *
 * <p>Testability: input and output are passed in, so tests drive the shell with a script.
 */
public final class CLIApplication {

    private final OrchestrationService service;
    private final BufferedReader in;
    private final PrintStream out;
    private final boolean showPrompt;

    public CLIApplication(OrchestrationService service, BufferedReader in, PrintStream out, boolean showPrompt) {
        this.service = Objects.requireNonNull(service);
        this.in = Objects.requireNonNull(in);
        this.out = Objects.requireNonNull(out);
        this.showPrompt = showPrompt;
        service.addListener(this::printEvent);
    }

    /** Runs until {@code exit} or end of input. Does not stop the processes; the caller does that. */
    public void run() throws IOException {
        out.println("ContainerCraft shell. Type 'help' for commands, 'exit' to quit.");
        while (true) {
            if (showPrompt) {
                out.print("cc> ");
                out.flush();
            }
            String line = in.readLine();
            if (line == null) {
                return;                                     // end of input (Ctrl+Z / Ctrl+D or end of script)
            }
            // Windows PowerShell puts a UTF-8 byte-order mark (EF BB BF) in front of text piped into a
            // program, and Notepad may save script files with one. It is invisible but would stick to
            // the first word ("\uFEFFstatus" is an unknown command), so drop it.
            if (line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            if (!showPrompt && !line.isBlank() && !line.strip().startsWith("#")) {
                out.println("cc> " + line.strip());         // echo commands when running a script
            }
            Command cmd;
            try {
                cmd = CommandParser.parse(line);
            } catch (CommandParseException e) {
                out.println("error: " + e.getMessage());
                continue;
            }
            if (cmd == null) {
                continue;
            }
            if (cmd instanceof Command.Exit) {
                return;
            }
            try {
                execute(cmd);
            } catch (IllegalArgumentException e) {        // unknown workload, duplicate deploy, ...
                out.println("error: " + e.getMessage());
            } catch (IOException | RuntimeException e) {
                out.println("error: " + e);
            }
        }
    }

    /** Executes one command. The switch is exhaustive because {@link Command} is sealed. */
    void execute(Command cmd) throws IOException {
        switch (cmd) {
            case Command.Deploy d -> {
                WorkloadView v = service.deploy(d.config());
                out.printf("deployed %s (%d instance%s)%n", v.name(), v.instances().size(),
                        v.instances().size() == 1 ? "" : "s");
                printInstances(v);
            }
            case Command.ListAll l -> printList(service.list());
            case Command.Status s -> printStatus(service.status(s.name()));
            case Command.Start s -> printStatus(service.start(s.name()));
            case Command.Stop s -> {
                service.stop(s.name());
                out.println("stopped " + s.name() + " (it will not be restarted automatically; use 'start')");
            }
            case Command.Restart r -> printStatus(service.restart(r.name()));
            case Command.Scale s -> printStatus(service.scale(s.name(), s.instances()));
            case Command.Remove r -> {
                service.remove(r.name());
                out.println("removed " + r.name() + " (log files are kept)");
            }
            case Command.SetStrategy s -> {
                WorkloadView v = service.setStrategy(s.name(), s.strategy());
                out.println("strategy of " + v.name() + " is now " + v.config().restartStrategy()
                        + " (applies from the next failure)");
            }
            case Command.Reconcile r -> {
                var actions = service.reconcileNow();
                if (actions.isEmpty()) {
                    out.println("reconcile: every workload matches its desired state");
                }
                actions.forEach(a -> out.println("reconcile: " + a));
            }
            case Command.Metrics m -> {
                var rows = service.metrics(m.name());
                if (rows.isEmpty()) {
                    out.println("(no workloads)");
                } else {
                    out.println("metrics (each workload observed from its first start in this shell; "
                            + rows.get(0).workload() + ": " + rows.get(0).observed().toSeconds() + "s):");
                    out.print(com.containercraft.evaluation.WorkloadMetrics.table(rows));
                }
            }
            case Command.ChaosCrash c -> out.println(service.chaosCrash(c.instanceId(), c.confirmed()));
            case Command.Events e -> IncidentCli.printEvents(service.events(), e.name(), e.last(), out);
            case Command.Incidents i -> IncidentCli.printIncidents(service.incidents(), out);
            case Command.Recommend r -> {
                out.println("evaluating strategies against the latest incident of " + r.workload()
                        + " (simulated replay) ...");
                var res = service.recommend(r.workload(), r.incidentId(), r.compare(), r.weights());
                out.print(res.report().format());
                out.println();
                out.print(res.recommendation().format());
                out.println("report files: " + String.join(", ", res.files().stream().map(Object::toString).toList()));
                res.pending().ifPresentOrElse(
                        p -> out.println("Nothing has been changed. Type 'approve' to switch " + p.workload() + " from "
                                + p.from() + " to " + p.to() + ", or 'reject' to keep it."),
                        () -> out.println("Nothing to change."));
            }
            case Command.Approve a -> out.println(service.approveRecommendation());
            case Command.Reject r -> out.println(service.rejectRecommendation());
            case Command.IncidentShow s -> IncidentCli.show(IncidentCli.events(service.events()), service.now(), s.id(), out);
            case Command.IncidentReplay r -> out.print(IncidentCli.replay(IncidentCli.events(service.events()),
                    service.now(), r.id(), r.compare(), r.duration(), 42));
            case Command.Logs l -> {
                List<String> lines = service.logs(l.name(), l.instanceId(), l.lines(), l.stderr());
                if (lines.isEmpty()) {
                    out.println("(log is empty)");
                }
                lines.forEach(line -> out.println("  " + line));
            }
            case Command.Sleep s -> {
                try {
                    Thread.sleep(s.millis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            case Command.Help h -> out.print(HELP);
            case Command.Exit e -> { /* handled in run() */ }
        }
    }

    private void printEvent(ProcessInstance inst, StateChange c) {
        out.printf("[event] %s %s -> %s (%s)%n", inst.instanceId(), c.from(), c.to(), c.reason());
    }

    private void printList(List<WorkloadView> views) {
        if (views.isEmpty()) {
            out.println("no workloads deployed");
            return;
        }
        out.printf("%-20s %-9s %-8s %s%n", "NAME", "RUNNING", "STATUS", "COMMAND");
        for (WorkloadView v : views) {
            out.printf("%-20s %-9s %-8s %s%n", v.name(),
                    v.running() + "/" + v.config().desiredInstances(),
                    v.stopped() ? "stopped" : "active",
                    String.join(" ", v.config().command()));
        }
    }

    private void printStatus(WorkloadView v) {
        out.printf("%s: %d/%d running, %s, strategy=%s, health=%s%n", v.name(), v.running(),
                v.config().desiredInstances(), v.stopped() ? "stopped by user" : "active",
                v.config().restartStrategy(), v.config().healthCheck().spec());
        out.println("  command: " + String.join(" ", v.config().command()));
        printInstances(v);
    }

    private void printInstances(WorkloadView v) {
        if (v.instances().isEmpty()) {
            return;
        }
        out.printf("  %-22s %-10s %-8s %-5s %-8s %-9s %-10s %s%n",
                "INSTANCE", "STATE", "PID", "RUNS", "RESTARTS", "UPTIME", "LAST EXIT", "STRATEGY");
        for (InstanceView i : v.instances()) {
            out.printf("  %-22s %-10s %-8s %-5d %-8d %-9s %-10s %s%n", i.instanceId(), i.state(),
                    i.pid() > 0 ? Long.toString(i.pid()) : "-", i.runs(), i.restarts(), format(i.uptime()),
                    i.lastExitCode() == null ? "-" : "code " + i.lastExitCode(),
                    strategyText(i));
            if (i.lastError() != null) {
                out.println("      launch error: " + i.lastError());
            }
        }
    }

    /** "attempt 2/5, retry in 4s" style summary; "-" if nothing to say. */
    private String strategyText(InstanceView i) {
        String s = i.strategyState() == null ? "" : i.strategyState();
        if (i.nextRetryAt() != null) {
            Duration left = Duration.between(service.time().now(), i.nextRetryAt());
            s += (s.isEmpty() ? "" : ", ") + "retry in " + format(left.isNegative() ? Duration.ZERO : left);
        }
        return s.isEmpty() ? "-" : s;
    }

    private static String format(Duration d) {
        if (d == null) {
            return "-";
        }
        long s = d.toSeconds();
        return s < 60 ? s + "s" : s < 3600 ? (s / 60) + "m" + (s % 60) + "s" : (s / 3600) + "h" + (s % 3600 / 60) + "m";
    }

    static final String HELP = """
            Commands:
              deploy <name> [--instances N] [--dir PATH] [--env KEY=VALUE]... [--strategy S]
                     [--health alive|tcp:PORT] [--grace SECONDS] -- <program> [args...]
                                     register a workload and start its instances
              list                   all workloads (alias: ls, ps)
              status <name>          instances, states, PIDs, uptime, last exit code
              stop <name>            stop all instances; stays stopped until 'start'
              start <name>           start the instances that are down
              restart <name>         stop and start all instances
              scale <name> <N>       change the number of instances
              remove <name>          stop and forget a workload (logs are kept)
              set-strategy <name> <S>
                                     change the restart strategy (applies from the next failure)
              reconcile              compare desired and actual instances now and fix differences
              logs <name> [--instance ID] [--lines N] [--stderr]
                                     last lines of an instance's stdout (or stderr)
              metrics [name]         downtime, failures, restarts, MTTR ... while this shell runs
              chaos-crash <instance-id> [--confirm]
                                     chaos test: forcibly end one running instance launched by
                                     ContainerCraft (needs --confirm); its strategy then reacts
              events [name] [--last N]
                                     recorded events (append-only log events.jsonl; default last 30)
              incidents              failures grouped into incidents (from the event log)
              incident show <id>     one incident: cause, failures, downtime, timeline
              incident replay <id> [--compare S]... [--duration D]
                                     replay the incident's failure conditions in the simulation
                                     under its strategy and others, and compare (simulated)
              recommend <name> [--incident ID] [--compare S]... [--weights W]
                                     replay the workload's latest incident under its strategy and
                                     others, score them, recommend one; writes a report to
                                     <data>/reports. W: balanced (default), lowest-downtime,
                                     fewest-restarts, highest-success, or recovery,efficiency,success
              approve                apply the pending recommendation (set-strategy)
              reject                 discard the pending recommendation
              sleep <ms>             wait (useful in scripts)
              help                   this text
              exit                   stop all processes and leave (workloads are restored next time)
            Restart strategies (S):
              always[:delay=1s]
              on-failure[:delay=1s]                           restart only after a non-zero exit
              backoff[:initial=1s,max=30s,multiplier=2,attempts=5,reset=30s]
              circuit-breaker[:threshold=3,window=60s,cooldown=30s,delay=1s,reset=30s,maxOpen=0]
            A crashed instance goes FAILED -> BACKOFF -> RESTARTING -> RUNNING; when a strategy gives up
            it stays in CRASH_LOOP until you run 'restart' or 'start'. Stopped workloads are never restarted.
            """;
}
