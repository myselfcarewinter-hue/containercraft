package com.containercraft.cli;

import com.containercraft.config.ConfigValidationException;
import com.containercraft.config.HealthCheckConfig;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.recovery.StrategyFactory;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns one line typed in the shell into a {@link Command}.
 *
 * <p><b>Tokenizing:</b> words are split on spaces; text inside double or single quotes stays one
 * word ({@code --env "GREETING=hello world"}). A backslash is <em>not</em> an escape character,
 * so Windows paths such as {@code samples\flaky.py} work unchanged.
 *
 * <p>Pure functions, no state: safe to use from any thread, easy to unit-test.
 */
public final class CommandParser {

    private CommandParser() {
    }

    /** Splits a line into words, honouring quotes. */
    public static List<String> tokenize(String line) throws CommandParseException {
        List<String> words = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inWord = false;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                inWord = true;
            } else if (Character.isWhitespace(c)) {
                if (inWord) {
                    words.add(cur.toString());
                    cur.setLength(0);
                    inWord = false;
                }
            } else {
                cur.append(c);
                inWord = true;
            }
        }
        if (quote != 0) {
            throw new CommandParseException("missing closing " + quote);
        }
        if (inWord) {
            words.add(cur.toString());
        }
        return words;
    }

    /**
     * Parses one line.
     *
     * @return the command, or {@code null} for an empty line or a {@code #} comment
     */
    public static Command parse(String line) throws CommandParseException {
        String trimmed = line.strip();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return null;
        }
        List<String> w = tokenize(trimmed);
        String verb = w.get(0).toLowerCase();
        List<String> args = w.subList(1, w.size());
        return switch (verb) {
            case "deploy" -> parseDeploy(args);
            case "list", "ls", "ps" -> { noArgs(verb, args); yield new Command.ListAll(); }
            case "status" -> new Command.Status(oneName(verb, args));
            case "start" -> new Command.Start(oneName(verb, args));
            case "stop" -> new Command.Stop(oneName(verb, args));
            case "restart" -> new Command.Restart(oneName(verb, args));
            case "remove", "rm" -> new Command.Remove(oneName(verb, args));
            case "scale" -> parseScale(args);
            case "set-strategy" -> parseSetStrategy(args);
            case "reconcile" -> { noArgs(verb, args); yield new Command.Reconcile(); }
            case "logs" -> parseLogs(args);
            case "metrics" -> parseMetrics(args);
            case "chaos-crash" -> parseChaosCrash(args);
            case "events" -> parseEvents(args);
            case "incidents" -> {
                if (!args.isEmpty()) {
                    throw new CommandParseException("usage: incidents");
                }
                yield new Command.Incidents();
            }
            case "incident" -> parseIncident(args);
            case "recommend" -> parseRecommend(args);
            case "approve" -> {
                if (!args.isEmpty()) {
                    throw new CommandParseException("usage: approve");
                }
                yield new Command.Approve();
            }
            case "reject" -> {
                if (!args.isEmpty()) {
                    throw new CommandParseException("usage: reject");
                }
                yield new Command.Reject();
            }
            case "sleep" -> parseSleep(args);
            case "help", "?" -> new Command.Help();
            case "exit", "quit" -> new Command.Exit();
            default -> throw new CommandParseException("unknown command '" + w.get(0) + "' (type 'help')");
        };
    }

    /**
     * {@code deploy <name> [--instances N] [--dir PATH] [--env K=V]... [--strategy S] [--health H]
     * [--grace SECONDS] -- <command...>}
     */
    private static Command parseDeploy(List<String> args) throws CommandParseException {
        int dashes = args.indexOf("--");
        if (args.isEmpty() || args.get(0).startsWith("--")) {
            throw new CommandParseException("usage: deploy <name> [options] -- <command> [args...]");
        }
        if (dashes < 0 || dashes == args.size() - 1) {
            throw new CommandParseException("deploy needs the program to run after '--', e.g. deploy web -- python app.py");
        }
        WorkloadConfig.Builder b = WorkloadConfig.builder(args.get(0))
                .command(List.copyOf(args.subList(dashes + 1, args.size())));
        List<String> opts = args.subList(1, dashes);
        for (int i = 0; i < opts.size(); i++) {
            String opt = opts.get(i);
            String value = valueAfter(opts, i++, opt);
            switch (opt) {
                case "--instances", "-n" -> b.desiredInstances(intValue(opt, value));
                case "--dir" -> b.workingDirectory(Path.of(value));
                case "--env" -> {
                    int eq = value.indexOf('=');
                    if (eq <= 0) {
                        throw new CommandParseException("--env expects KEY=VALUE, got '" + value + "'");
                    }
                    b.env(value.substring(0, eq), value.substring(eq + 1));
                }
                case "--strategy" -> b.restartStrategy(checkStrategy(value));
                case "--health" -> {
                    try {
                        b.healthCheck(HealthCheckConfig.parse(value));
                    } catch (IllegalArgumentException e) {
                        throw new CommandParseException(e.getMessage());
                    }
                }
                case "--grace" -> b.stopGracePeriod(Duration.ofSeconds(intValue(opt, value)));
                default -> throw new CommandParseException("unknown deploy option '" + opt + "'");
            }
        }
        try {
            return new Command.Deploy(b.build());
        } catch (ConfigValidationException e) {
            throw new CommandParseException("invalid workload: " + String.join("; ", e.errors()));
        }
    }

    /** {@code set-strategy <name> <spec>}, for example {@code set-strategy api backoff:max=10s}. */
    private static Command parseSetStrategy(List<String> args) throws CommandParseException {
        if (args.size() != 2) {
            throw new CommandParseException("usage: set-strategy <name> <strategy>  (e.g. backoff:initial=1s,max=30s)");
        }
        return new Command.SetStrategy(args.get(0), checkStrategy(args.get(1)));
    }

    /** Rejects a bad strategy while parsing, so the user sees the error before anything runs. */
    private static String checkStrategy(String spec) throws CommandParseException {
        try {
            StrategyFactory.validate(spec);
            return spec;
        } catch (IllegalArgumentException e) {
            throw new CommandParseException("invalid restart strategy: " + e.getMessage());
        }
    }

    private static Command parseScale(List<String> args) throws CommandParseException {
        if (args.size() != 2) {
            throw new CommandParseException("usage: scale <name> <instances>");
        }
        return new Command.Scale(args.get(0), intValue("instances", args.get(1)));
    }

    /** {@code logs <name> [--instance ID] [--lines N] [--stderr]} */
    private static Command parseLogs(List<String> args) throws CommandParseException {
        if (args.isEmpty() || args.get(0).startsWith("--")) {
            throw new CommandParseException("usage: logs <name> [--instance ID] [--lines N] [--stderr]");
        }
        String instance = null;
        int lines = 20;
        boolean stderr = false;
        for (int i = 1; i < args.size(); i++) {
            String opt = args.get(i);
            switch (opt) {
                case "--instance", "-i" -> instance = valueAfter(args, i++, opt);
                case "--lines", "-l" -> lines = intValue(opt, valueAfter(args, i++, opt));
                case "--stderr", "--err" -> stderr = true;
                default -> throw new CommandParseException("unknown logs option '" + opt + "'");
            }
        }
        if (lines <= 0) {
            throw new CommandParseException("--lines must be > 0");
        }
        return new Command.Logs(args.get(0), instance, lines, stderr);
    }

    /** {@code metrics [name]} */
    private static Command parseMetrics(List<String> args) throws CommandParseException {
        if (args.size() > 1) {
            throw new CommandParseException("usage: metrics [name]");
        }
        return new Command.Metrics(args.isEmpty() ? null : args.get(0));
    }

    /** {@code chaos-crash <instance-id> [--confirm]} */
    private static Command parseChaosCrash(List<String> args) throws CommandParseException {
        if (args.isEmpty() || args.size() > 2 || args.get(0).startsWith("--")
                || (args.size() == 2 && !args.get(1).equals("--confirm"))) {
            throw new CommandParseException("usage: chaos-crash <instance-id> [--confirm]");
        }
        return new Command.ChaosCrash(args.get(0), args.size() == 2);
    }

    /** {@code events [name] [--last N]} (default: the last 30) */
    private static Command parseEvents(List<String> args) throws CommandParseException {
        String name = null;
        int last = 30;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("--last")) {
                last = intValue(a, valueAfter(args, i++, a));
            } else if (a.startsWith("--") || name != null) {
                throw new CommandParseException("usage: events [name] [--last N]");
            } else {
                name = a;
            }
        }
        if (last < 0) {
            throw new CommandParseException("--last must be >= 0 (0 = all)");
        }
        return new Command.Events(name, last);
    }

    /** {@code recommend <workload> [--incident ID] [--compare S]... [--weights W]} */
    private static Command parseRecommend(List<String> args) throws CommandParseException {
        String usage = "usage: recommend <workload> [--incident ID] [--compare S]... [--weights W]";
        if (args.isEmpty() || args.get(0).startsWith("--")) {
            throw new CommandParseException(usage);
        }
        String incident = null;
        List<String> compare = new java.util.ArrayList<>();
        com.containercraft.evaluation.Weights weights = com.containercraft.evaluation.Weights.BALANCED;
        for (int i = 1; i < args.size(); i++) {
            String opt = args.get(i);
            String v = valueAfter(args, i++, opt);
            switch (opt) {
                case "--incident" -> incident = v;
                case "--compare" -> compare.add(v);
                case "--weights", "--objective" -> {
                    try {
                        weights = com.containercraft.evaluation.Weights.parse(v);
                    } catch (IllegalArgumentException e) {
                        throw new CommandParseException(e.getMessage());
                    }
                }
                default -> throw new CommandParseException("unknown recommend option '" + opt + "'; " + usage);
            }
        }
        return new Command.Recommend(args.get(0), incident, List.copyOf(compare), weights);
    }

    /** {@code incident show <id>} or {@code incident replay <id> [--compare S]... [--duration D]} */
    private static Command parseIncident(List<String> args) throws CommandParseException {
        if (args.size() < 2 || args.get(1).startsWith("--")) {
            throw new CommandParseException("usage: incident show <id> | incident replay <id> [--compare S]... [--duration D]");
        }
        String id = args.get(1);
        switch (args.get(0)) {
            case "show" -> {
                if (args.size() != 2) {
                    throw new CommandParseException("usage: incident show <id>");
                }
                return new Command.IncidentShow(id);
            }
            case "replay" -> {
                List<String> compare = new java.util.ArrayList<>();
                java.time.Duration duration = null;
                for (int i = 2; i < args.size(); i++) {
                    String opt = args.get(i);
                    String v = valueAfter(args, i++, opt);
                    switch (opt) {
                        case "--compare" -> compare.add(v);
                        case "--duration" -> {
                            try {
                                duration = com.containercraft.util.Durations.parse(v);
                            } catch (IllegalArgumentException e) {
                                throw new CommandParseException("--duration: " + e.getMessage());
                            }
                        }
                        default -> throw new CommandParseException("unknown incident replay option '" + opt + "'");
                    }
                }
                return new Command.IncidentReplay(id, List.copyOf(compare), duration);
            }
            default -> throw new CommandParseException("usage: incident show <id> | incident replay <id> ...");
        }
    }

    private static Command parseSleep(List<String> args) throws CommandParseException {
        if (args.size() != 1) {
            throw new CommandParseException("usage: sleep <milliseconds>");
        }
        int ms = intValue("milliseconds", args.get(0));
        if (ms < 0) {
            throw new CommandParseException("sleep needs a value >= 0");
        }
        return new Command.Sleep(ms);
    }

    private static String oneName(String verb, List<String> args) throws CommandParseException {
        if (args.size() != 1) {
            throw new CommandParseException("usage: " + verb + " <name>");
        }
        return args.get(0);
    }

    private static void noArgs(String verb, List<String> args) throws CommandParseException {
        if (!args.isEmpty()) {
            throw new CommandParseException(verb + " takes no arguments");
        }
    }

    private static String valueAfter(List<String> words, int i, String opt) throws CommandParseException {
        if (i + 1 >= words.size()) {
            throw new CommandParseException(opt + " needs a value");
        }
        return words.get(i + 1);
    }

    private static int intValue(String what, String text) throws CommandParseException {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new CommandParseException(what + " must be a whole number, got '" + text + "'");
        }
    }
}
