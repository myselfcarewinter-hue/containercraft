package com.containercraft.cli;

import com.containercraft.events.DomainEvent;
import com.containercraft.events.EventLog;
import com.containercraft.incident.IncidentManager;
import com.containercraft.incident.IncidentReplayEngine;
import com.containercraft.model.Incident;
import com.containercraft.util.Durations;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Event and incident commands (Phase 6), shared by the offline one-shot commands and the shell.
 *
 * <pre>
 *   events    [--data DIR | --log FILE] [--workload W] [--last N]
 *   incidents [--data DIR | --log FILE]
 *   incident show   ID [--data DIR | --log FILE]
 *   incident replay ID [--data DIR | --log FILE] [--compare STRATEGY]... [--duration 10m] [--seed N]
 * </pre>
 * Offline commands only read the log (decision 1); they never change it, and a damaged last line
 * (an interrupted write) is skipped. Offline, "now" is the time of the last event.
 */
public final class IncidentCli {

    /** Strategies tried when {@code incident replay} gets no {@code --compare}. */
    public static final List<String> DEFAULT_ALTERNATIVES = IncidentReplayEngine.DEFAULT_ALTERNATIVES;

    private IncidentCli() {
    }

    // ------------------------------------------------------------------ offline entry points

    public static int events(String[] args, PrintStream out, PrintStream err) {
        return run("events", args, out, err, (o, stored) -> printEvents(stored, o.workload, o.last, out));
    }

    public static int incidents(String[] args, PrintStream out, PrintStream err) {
        return run("incidents", args, out, err, (o, stored) -> {
            List<DomainEvent> events = events(stored);
            printIncidents(IncidentManager.withDefaults().incidents(events, lastTime(events)), out);
        });
    }

    public static int incident(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 2 || !(args[0].equals("show") || args[0].equals("replay"))) {
            err.println("usage: incident show <ID> [--data DIR | --log FILE]");
            err.println("       incident replay <ID> [--data DIR | --log FILE] [--compare STRATEGY]... [--duration D] [--seed N]");
            return 2;
        }
        String sub = args[0];
        String id = args[1];
        String[] rest = java.util.Arrays.copyOfRange(args, 2, args.length);
        return run("incident " + sub, rest, out, err, (o, stored) -> {
            List<DomainEvent> events = events(stored);
            Instant now = lastTime(events);
            if (sub.equals("show")) {
                show(events, now, id, out);
            } else {
                out.print(replay(events, now, id, o.compare, o.duration, o.seed));
            }
        });
    }

    // ------------------------------------------------------------------ shared by the shell

    /** Prints events, optionally of one workload, the last {@code last} of them (0 = all). */
    public static void printEvents(List<EventLog.Stored> stored, String workload, int last, PrintStream out) {
        List<EventLog.Stored> list = stored.stream()
                .filter(s -> workload == null || s.event().workload().equals(workload))
                .toList();
        if (last > 0 && list.size() > last) {
            list = list.subList(list.size() - last, list.size());
        }
        if (list.isEmpty()) {
            out.println("(no events)");
        }
        for (EventLog.Stored s : list) {
            out.println(eventLine(s.seq(), s.event()));
        }
    }

    static String eventLine(long seq, DomainEvent e) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "%5d  %s  %-19s %-12s", seq, time(e.at()), e.type(),
                e.instanceId() != null ? e.instanceId() : e.workload()));
        e.get("from").ifPresent(f -> sb.append(' ').append(f).append(" -> ").append(e.get("to").orElse("?")));
        e.get("reason").ifPresent(r -> sb.append("  (").append(r).append(')'));
        e.get("detail").ifPresent(d -> sb.append("  ").append(d));
        if (e.experiment() != null) {
            sb.append("  [").append(e.experiment()).append(']');
        }
        return sb.toString();
    }

    public static void printIncidents(List<Incident> incidents, PrintStream out) {
        if (incidents.isEmpty()) {
            out.println("(no incidents)");
            return;
        }
        String fmt = "%-8s %-12s %-9s %-16s %-20s %-24s %5s %8s %5s %9s %9s  %s%n";
        out.printf(Locale.ROOT, fmt, "ID", "WORKLOAD", "STATUS", "KIND", "CAUSE", "START", "FAILS", "RESTARTS",
                "LOOPS", "DOWNTIME", "RECOVERY", "STRATEGY");
        for (Incident i : incidents) {
            out.printf(Locale.ROOT, fmt, i.id(), i.workload(), i.status(), i.kind(), cut(i.cause(), 20), time(i.start()),
                    i.failures(), i.restartAttempts(), i.crashLoopEntries(), Durations.format(i.downtime()),
                    i.recoveryDuration().map(Durations::format).orElse("-"), i.strategy());
        }
        out.println("RECOVERY: first failure until every failed instance was up again (resolved = stayed up 30 s).");
    }

    /** {@code incident show}: every field, the failures, and the timeline. */
    public static void show(List<DomainEvent> events, Instant now, String id, PrintStream out) {
        Incident i = find(events, now, id);
        out.println("incident " + i.id() + "  " + i.workload() + "  " + i.status() + "  " + i.kind());
        out.println("  cause:          " + i.cause() + "  (" + i.causeDetail() + ")");
        out.println("  started:        " + time(i.start()));
        out.println("  ended:          " + i.end().map(IncidentCli::time).orElse("- (open; observed until "
                + time(i.observedUntil()) + ")") + (i.endReason().isEmpty() ? "" : "  (" + i.endReason() + ")"));
        out.println("  strategy:       " + i.strategy());
        out.println("  experiment:     " + i.experiment().orElse("-"));
        out.println("  instances:      " + String.join(", ", i.instances().stream().sorted().toList())
                + "  (desired " + i.desired() + ")");
        out.println("  failures:       " + i.failures() + ", restart attempts " + i.restartAttempts()
                + ", crash-loop entries " + i.crashLoopEntries());
        out.println("  downtime:       " + Durations.format(i.downtime()));
        out.println("  recovery:       " + i.recoveryDuration().map(Durations::format).orElse("-"));
        out.println("  startup (est.): " + Durations.format(i.startupEstimate()));
        out.println("  failure events: " + i.failureEventIds().size() + ", recovery events: " + i.recoveryEventIds().size());
        out.println("  failures (time since start, how long the run had been up):");
        for (Incident.FailurePoint p : i.failurePoints()) {
            out.printf(Locale.ROOT, "    +%-9s %-12s up %s%n", Durations.format(Duration.between(i.start(), p.at())),
                    p.instanceId(), p.upFor().map(Durations::format).orElse("- (not ready yet)"));
        }
        out.println("  timeline:");
        List<DomainEvent> timeline = IncidentManager.timeline(events, i);
        for (DomainEvent e : timeline) {
            out.println("    +" + Durations.format(Duration.between(i.start(), e.at())) + "  " + e.type() + "  "
                    + (e.instanceId() != null ? e.instanceId() : e.workload())
                    + e.get("to").map(t -> " -> " + t).orElse("")
                    + e.get("reason").map(r -> "  (" + r + ")").orElse(""));
        }
    }

    /** {@code incident replay}: the comparison report as text. */
    public static String replay(List<DomainEvent> events, Instant now, String id, List<String> compare,
                                Duration duration, long seed) {
        Incident i = find(events, now, id);
        IncidentReplayEngine engine = new IncidentReplayEngine(IncidentManager.withDefaults(), seed);
        List<String> alternatives = compare.isEmpty() ? DEFAULT_ALTERNATIVES : compare;
        return engine.compare(i, IncidentManager.resources(events, i.workload()), alternatives, duration).format();
    }

    private static Incident find(List<DomainEvent> events, Instant now, String id) {
        return IncidentManager.withDefaults().find(events, now, id)
                .orElseThrow(() -> new IllegalArgumentException("no incident '" + id + "' (see 'incidents')"));
    }

    public static List<DomainEvent> events(List<EventLog.Stored> stored) {
        return stored.stream().map(EventLog.Stored::event).toList();
    }

    private static Instant lastTime(List<DomainEvent> events) {
        return events.isEmpty() ? Instant.EPOCH : events.get(events.size() - 1).at();
    }

    /** Times to the millisecond: real clocks give nanoseconds, which only clutter the output. */
    static String time(Instant at) {
        return at.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
    }

    private static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "~";
    }

    // ------------------------------------------------------------------ option parsing

    private static final class Options {
        Path data = Path.of("cc-data");
        Path log;
        String workload;
        int last;
        final List<String> compare = new ArrayList<>();
        Duration duration;
        long seed = 42;

        Path file() {
            return log != null ? log : data.resolve("events.jsonl");
        }
    }

    @FunctionalInterface
    private interface Action {
        void run(Options o, List<EventLog.Stored> stored) throws IOException;
    }

    private static int run(String name, String[] args, PrintStream out, PrintStream err, Action action) {
        Options o = new Options();
        try {
            for (int i = 0; i < args.length; i++) {
                String opt = args[i];
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException(opt + " needs a value");
                }
                String v = args[++i];
                switch (opt) {
                    case "--data" -> o.data = Path.of(v);
                    case "--log" -> o.log = Path.of(v);
                    case "--workload" -> o.workload = v;
                    case "--last" -> o.last = Integer.parseInt(v);
                    case "--compare" -> o.compare.add(v);
                    case "--duration" -> o.duration = Durations.parse(v);
                    case "--seed" -> o.seed = Long.parseLong(v);
                    default -> throw new IllegalArgumentException("unknown option " + opt);
                }
            }
            Path file = o.file();
            if (!Files.exists(file)) {
                throw new IllegalArgumentException("no event log at " + file
                        + " (use --data DIR of a shell data directory, or --log FILE)");
            }
            action.run(o, EventLog.read(file));
            return 0;
        } catch (IOException e) {
            err.println(name + ": " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException e) {
            err.println(name + ": " + e.getMessage());
            return 2;
        }
    }
}
