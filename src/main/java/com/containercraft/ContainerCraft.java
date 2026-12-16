package com.containercraft;

import com.containercraft.cli.CLIApplication;
import com.containercraft.cli.ChartCli;
import com.containercraft.cli.EvaluationCli;
import com.containercraft.cli.IncidentCli;
import com.containercraft.cli.SimulationCli;
import com.containercraft.config.ConfigValidationException;
import com.containercraft.control.OrchestrationService;
import com.containercraft.control.RestoreReport;
import com.containercraft.config.WorkloadConfig;
import com.containercraft.runner.ExitInfo;
import com.containercraft.runner.LaunchException;
import com.containercraft.runner.OsProcessRunner;
import com.containercraft.runner.RunHandle;
import com.containercraft.util.IdGenerator;
import com.containercraft.util.LogTail;
import com.containercraft.util.TimeProvider;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Entry point.
 *
 * <ul>
 *   <li>{@code shell} (Phase 2, the main mode): an interactive shell that keeps supervising
 *       processes between commands. See {@link CLIApplication}.</li>
 *   <li>{@code run} (Phase 1): launches one real process, waits for it, and reports how it ended.</li>
 *   <li>{@code simulate} and {@code compare-schedulers} (Phase 4) and {@code chaos} (Phase 5):
 *       offline simulation on virtual time; see {@link SimulationCli}.</li>
 * </ul>
 *
 * <pre>
 * java -jar target/containercraft-0.1.0-SNAPSHOT.jar shell
 * java -jar target/containercraft-0.1.0-SNAPSHOT.jar run --name demo -- python samples/flaky.py
 * </pre>
 */
public final class ContainerCraft {

    private ContainerCraft() {
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            usage();
            System.exit(2);
        }
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        int code = switch (args[0]) {
            case "shell" -> shell(rest);
            case "run" -> run(rest);
            case "simulate" -> SimulationCli.simulate(rest, System.out, System.err);              // Phase 4
            case "compare-schedulers" -> SimulationCli.compareSchedulers(rest, System.out, System.err);
            case "chaos" -> SimulationCli.chaos(rest, System.out, System.err);                    // Phase 5
            case "events" -> IncidentCli.events(rest, System.out, System.err);                    // Phase 6
            case "incidents" -> IncidentCli.incidents(rest, System.out, System.err);
            case "incident" -> IncidentCli.incident(rest, System.out, System.err);
            case "compare" -> EvaluationCli.compare(rest, System.out, System.err);                // Phase 7
            case "recommend" -> EvaluationCli.recommend(rest, System.out, System.err);
            case "report" -> EvaluationCli.report(rest, System.out, System.err);
            case "chart" -> ChartCli.chart(rest, System.out, System.err);                         // Phase 8
            case "gui" -> com.containercraft.ui.GuiLauncher.launch(rest);                          // desktop app
            default -> {
                usage();
                yield 2;
            }
        };
        System.exit(code);
    }

    /**
     * {@code shell [--data DIR] [--no-autostart] [--no-prompt]}: restores saved workloads, then reads
     * commands from the keyboard (or from a piped script) until {@code exit}.
     */
    private static int shell(String[] args) {
        Path dataDir = Path.of("cc-data");
        boolean autostart = true;
        boolean prompt = System.console() != null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--data" -> {
                    if (i + 1 >= args.length) {
                        System.err.println("--data needs a directory");
                        return 2;
                    }
                    dataDir = Path.of(args[++i]);
                }
                case "--no-autostart" -> autostart = false;
                case "--no-prompt" -> prompt = false;
                default -> {
                    System.err.println("Unknown option: " + args[i]);
                    usage();
                    return 2;
                }
            }
        }

        OrchestrationService service;
        try {
            service = OrchestrationService.create(dataDir);
        } catch (com.containercraft.persistence.DataDirectoryInUseException | java.io.UncheckedIOException e) {
            System.err.println("[containercraft] " + e.getMessage());
            return 1;
        }
        // Ctrl+C or closing the window: stop our child processes instead of leaving orphans.
        Runtime.getRuntime().addShutdownHook(new Thread(service::close, "cc-shutdown"));

        try {
            RestoreReport r = service.restore(autostart);
            System.out.println("[containercraft] data directory: " + dataDir.toAbsolutePath());
            r.orphansStopped().forEach(o ->
                    System.out.println("[containercraft] stopped leftover process from an earlier run: " + o));
            r.warnings().forEach(w -> System.out.println("[containercraft] warning: " + w));
            if (!r.workloads().isEmpty()) {
                System.out.println("[containercraft] restored workloads: " + String.join(", ", r.workloads())
                        + (r.started().isEmpty() ? "" : "; started " + String.join(", ", r.started())));
            }
        } catch (IOException e) {
            // Do not continue: saving later would overwrite the user's saved workloads.
            System.err.println("[containercraft] cannot load saved state: " + e.getMessage());
            System.err.println("[containercraft] fix or move the file, then start again.");
            service.close();
            return 1;
        }

        Charset cs = System.console() != null ? System.console().charset() : Charset.defaultCharset();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, cs));
        try {
            CLIApplication cli = new CLIApplication(service, in, System.out, prompt);
            // Phase 3: periodic reconciliation (5 s) and health checks (2 s) on the control thread.
            service.startSupervision(OrchestrationService.Settings.DEFAULT);
            cli.run();
        } catch (IOException e) {
            System.err.println("[containercraft] input error: " + e.getMessage());
        }
        System.out.println("[containercraft] stopping all processes ...");
        service.close();
        System.out.println("[containercraft] bye");
        return 0;
    }

    private static int run(String[] args) {
        String name = null;
        Path dir = null;
        Path logRoot = Path.of("cc-data", "logs");
        List<String[]> env = new ArrayList<>();
        List<String> command = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--name" -> name = args[++i];
                case "--dir" -> dir = Path.of(args[++i]);
                case "--logs" -> logRoot = Path.of(args[++i]);
                case "--env" -> env.add(args[++i].split("=", 2));
                case "--" -> {
                    command.addAll(Arrays.asList(args).subList(i + 1, args.length));
                    i = args.length;
                }
                default -> {
                    System.err.println("Unknown option: " + args[i]);
                    usage();
                    return 2;
                }
            }
        }

        WorkloadConfig config;
        try {
            WorkloadConfig.Builder b = WorkloadConfig.builder(name).command(command).workingDirectory(dir);
            for (String[] kv : env) {
                b.env(kv[0], kv.length > 1 ? kv[1] : "");
            }
            config = b.build();
        } catch (ConfigValidationException e) {
            e.errors().forEach(msg -> System.err.println("config error: " + msg));
            return 2;
        }

        OsProcessRunner runner = new OsProcessRunner(logRoot, TimeProvider.system());
        // Ctrl+C: stop our child process instead of leaving it orphaned.
        Runtime.getRuntime().addShutdownHook(new Thread(runner::close, "cc-shutdown"));

        String instanceId = new IdGenerator().nextInstanceId(config.name());
        RunHandle handle;
        try {
            handle = runner.start(config, instanceId);
        } catch (LaunchException e) {
            System.err.println("launch failed: " + e.getMessage());
            return 1;
        }

        System.out.println("[containercraft] started " + instanceId + " pid=" + handle.pid().getAsLong());
        System.out.println("[containercraft] stdout -> " + handle.stdoutLog().orElseThrow());
        System.out.println("[containercraft] stderr -> " + handle.stderrLog().orElseThrow());

        ExitInfo exit = handle.onExit().join();
        String verdict = exit.stopRequested() ? "STOPPED (requested)"
                : exit.isFailure() ? "CRASHED" : "EXITED normally";
        System.out.printf("[containercraft] %s %s exitCode=%d uptime=%dms%n",
                instanceId, verdict, exit.exitCode(), exit.uptime().toMillis());
        printTail("stdout", handle.stdoutLog().orElseThrow());
        printTail("stderr", handle.stderrLog().orElseThrow());
        return exit.isFailure() ? 1 : 0;
    }

    private static void printTail(String label, Path file) {
        try {
            List<String> lines = LogTail.lastLines(file, 5);
            if (!lines.isEmpty()) {
                System.out.println("[containercraft] last " + label + " lines:");
                lines.forEach(l -> System.out.println("    " + l));
            }
        } catch (IOException e) {
            System.err.println("could not read " + file + ": " + e.getMessage());
        }
    }

    private static void usage() {
        System.err.println("""
                Usage:
                  containercraft shell [--data <dir>] [--no-autostart] [--no-prompt]
                  containercraft gui [--data <dir>]          (desktop app; same supervisor as the shell)
                  containercraft run --name <name> [--dir <path>] [--logs <dir>] [--env KEY=VALUE]... -- <command> [args...]
                  containercraft simulate [--seed N] [--duration 10m] [--nodes 4] [--node-cpu M] [--node-mem MB] [--scheduler least-loaded]
                                          [--workloads 3] [--instances 2] [--strategy backoff]
                                          [--failure random:mttf=2m | crash-loop:after=3s,until=5m | none]
                                          [--startup 2s] [--timeline 25]
                  containercraft compare-schedulers [--nodes 4] [--requests 12] [--seed N]
                  containercraft chaos [simulate options] --scenario SPEC [--scenario SPEC]...
                                       [--chaos-seed N] [--compare STRATEGY]... [--injections 30]
                    scenarios: crash:target=svc-1-1,at=30s
                               random-crash:p=0.1,every=10s[,target=svc-1][,from=0s][,until=5m]
                               startup-delay:target=svc-1,extra=20s,from=1m,until=3m
                               resource-spike:target=svc-1,cpu=2,mem=3,at=1m,for=2m
                               node-overload:node=node-1,cpu=2000,mem=6000,at=1m,for=2m
                               repeated-failure:target=svc-1-1,times=5,every=10s,at=30s
                  (schedulers: round-robin, least-loaded, bin-packing)
                  simulate / chaos: add --save-events FILE to write the run's events as an event log
                  containercraft events    [--data <dir> | --log <file>] [--workload W] [--last N]
                  containercraft incidents [--data <dir> | --log <file>]
                  containercraft incident show   <ID> [--data <dir> | --log <file>]
                  containercraft incident replay <ID> [--data <dir> | --log <file>] [--compare STRATEGY]...
                                                 [--duration D] [--seed N]
                    (offline: they only read <dir>/events.jsonl, default cc-data)
                  containercraft compare --incident <ID> [--data <dir> | --log <file>] [--compare STRATEGY]...
                  containercraft compare [simulate options] --scenario SPEC... [--compare STRATEGY]... [--runs 5]
                                 (both: [--report-dir reports] [--id ID]; writes <id>.json, <id>.csv, <id>-runs.csv)
                  containercraft recommend --report <file.json> [--weights W] [--current STRATEGY]
                  containercraft recommend --incident <ID> [--data <dir> | --log <file>] [--compare STRATEGY]... [--weights W]
                    W: balanced (default), lowest-downtime, fewest-restarts, highest-success, or r,e,s
                  containercraft report [<file|id>] [--dir reports]
                  containercraft compare-schedulers [...] [--runs N] [--report-dir DIR] [--id ID]   (scheduling metrics CSV/JSON)
                  containercraft chart <report.json> [--out DIR]   (SVG bar charts from a saved report)

                Examples:
                  containercraft shell
                  containercraft run --name hello-java -- java samples/Hello.java
                  containercraft run --name flaky-py  -- python samples/flaky.py    (python3 on Linux/macOS)
                  containercraft run --name hello-c   -- ./samples/hello
                """);
    }
}
