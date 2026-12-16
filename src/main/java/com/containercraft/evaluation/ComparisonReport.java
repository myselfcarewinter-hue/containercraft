package com.containercraft.evaluation;

import com.containercraft.util.Durations;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Result of one policy evaluation: the same scenario run under several strategies (spec Module K).
 * Immutable. Written as files by {@link #write}:
 * <ul>
 *   <li>{@code <id>.json}: everything, including every run; {@link #read} loads it back (the
 *       summary numbers in it are for readers; on reading they are recomputed from the runs);</li>
 *   <li>{@code <id>.csv}: one row per strategy (the summary);</li>
 *   <li>{@code <id>-runs.csv}: one row per strategy and run (for charts and statistics).</li>
 * </ul>
 * Times in files are milliseconds; a missing value is {@code null} in JSON and an empty CSV cell.
 *
 * @param id            report id (also the file name)
 * @param createdAt     when the evaluation was run (real time)
 * @param kind          {@code chaos} or {@code incident}
 * @param scenario      one line describing the conditions
 * @param configuration every setting that determines the result
 * @param seeds         the seeds used, the same for every strategy
 * @param results       one entry per strategy, in the order they were given
 * @param notes         remarks to show with the report (e.g. "deterministic: one run per strategy")
 */
public record ComparisonReport(String id, Instant createdAt, String kind, String scenario,
                               Map<String, String> configuration, List<Long> seeds,
                               List<StrategyResult> results, List<String> notes) {

    public static final int REPORT_VERSION = 1;

    /**
     * Pretty printer with "\n" line ends on every OS (Jackson's default uses the system line
     * separator), so the same report gives the same bytes on Windows and Linux.
     */
    static final com.fasterxml.jackson.core.util.DefaultPrettyPrinter LF_PRINTER =
            new com.fasterxml.jackson.core.util.DefaultPrettyPrinter()
                    .withObjectIndenter(new com.fasterxml.jackson.core.util.DefaultIndenter("  ", "\n"));

    private static final ObjectMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT)
            .defaultPrettyPrinter(LF_PRINTER).build();

    public ComparisonReport {
        if (id == null || !id.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("report id may use letters, digits, '.', '_' and '-' only: " + id);
        }
        if (results.isEmpty()) {
            throw new IllegalArgumentException("a report needs at least one strategy");
        }
        configuration = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(configuration));
        seeds = List.copyOf(seeds);
        results = List.copyOf(results);
        notes = List.copyOf(notes);
    }

    public Optional<StrategyResult> result(String strategy) {
        return results.stream().filter(r -> r.strategy().equals(strategy)).findFirst();
    }

    // ------------------------------------------------------------------ text

    /** Human-readable table. */
    public String format() {
        StringBuilder sb = new StringBuilder();
        sb.append("report ").append(id).append("  (").append(kind).append(", created ")
                .append(createdAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)).append(")\n");
        sb.append("scenario: ").append(scenario).append('\n');
        configuration.forEach((k, v) -> sb.append("  ").append(k).append(": ").append(v).append('\n'));
        sb.append("runs per strategy: ").append(seeds.size()).append(" (seeds ").append(seedText()).append(")\n");
        notes.forEach(n -> sb.append("note: ").append(n).append('\n'));
        sb.append('\n');
        int w = Math.max("STRATEGY".length(), results.stream().mapToInt(r -> r.strategy().length()).max().orElse(8));
        String fmt = "%-" + w + "s %9s %17s %8s %8s %8s %7s %6s %8s %8s %8s%n";
        sb.append(String.format(Locale.ROOT, fmt, "STRATEGY", "DOWNTIME", "(MIN-MAX)", "AVAIL", "FAILURES",
                "RESTARTS", "WASTED", "LOOPS", "MTTR", "MEDIAN", "SUCCESS"));
        for (StrategyResult r : results) {
            sb.append(String.format(Locale.ROOT, fmt, r.strategy(), Durations.format(r.meanDowntime()),
                    "(" + Durations.format(r.minDowntime()) + "-" + Durations.format(r.maxDowntime()) + ")",
                    String.format(Locale.ROOT, "%.2f%%", r.meanAvailability() * 100), one(r.meanFailures()),
                    one(r.meanRestarts()), one(r.meanWastedRestarts()), one(r.meanCrashLoopEntries()),
                    r.mttr().map(Durations::format).orElse("-"), r.medianRecovery().map(Durations::format).orElse("-"),
                    r.recoverySuccessRate().map(x -> String.format(Locale.ROOT, "%.0f%%", x * 100)).orElse("-")));
        }
        sb.append("Means over the runs; MTTR/MEDIAN over all recoveries of all runs; SUCCESS = recovered within\n")
                .append("5 min / decided episodes. '-' = not applicable (nothing recovered or decided). Simulated values.\n");
        return sb.toString();
    }

    private String seedText() {
        if (seeds.size() <= 6) {
            return String.join(", ", seeds.stream().map(String::valueOf).toList());
        }
        return seeds.get(0) + " .. " + seeds.get(seeds.size() - 1);
    }

    private static String one(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    // ------------------------------------------------------------------ CSV

    /** Summary CSV: one row per strategy. */
    public String toCsv() {
        StringBuilder sb = new StringBuilder("report,kind,strategy,runs,mean_downtime_ms,min_downtime_ms,max_downtime_ms,"
                + "mean_availability,mean_failures,mean_restarts,mean_wasted_restarts,mean_crash_loop_entries,"
                + "mttr_ms,median_recovery_ms,recovery_success_rate,mean_injected\n");
        for (StrategyResult r : results) {
            sb.append(String.join(",", csv(id), csv(kind), csv(r.strategy()), String.valueOf(r.runs().size()),
                    ms(r.meanDowntime()), ms(r.minDowntime()), ms(r.maxDowntime()), num(r.meanAvailability()),
                    num(r.meanFailures()), num(r.meanRestarts()), num(r.meanWastedRestarts()),
                    num(r.meanCrashLoopEntries()), r.mttr().map(ComparisonReport::ms).orElse(""),
                    r.medianRecovery().map(ComparisonReport::ms).orElse(""),
                    r.recoverySuccessRate().map(ComparisonReport::num).orElse(""), num(r.meanInjected()))).append('\n');
        }
        return sb.toString();
    }

    /** Per-run CSV: one row per strategy and seed. */
    public String runsCsv() {
        StringBuilder sb = new StringBuilder("report,strategy,seed,observed_ms,downtime_ms,availability,failures,restarts,"
                + "wasted_restarts,crash_loop_entries,recoveries,recovered_in_window,unrecovered,success_rate,"
                + "injected,recovery_times_ms\n");
        for (StrategyResult r : results) {
            for (RunMetrics m : r.runs()) {
                sb.append(String.join(",", csv(id), csv(r.strategy()), String.valueOf(m.seed()), ms(m.observed()),
                        ms(m.downtime()), num(m.availability()), String.valueOf(m.failures()),
                        String.valueOf(m.restarts()), String.valueOf(m.wastedRestarts()),
                        String.valueOf(m.crashLoopEntries()), String.valueOf(m.recoveries().size()),
                        String.valueOf(m.recoveredInWindow()), String.valueOf(m.unrecovered()),
                        m.successRate().map(ComparisonReport::num).orElse(""), String.valueOf(m.injected()),
                        csv(String.join(" ", m.recoveries().stream().map(ComparisonReport::ms).toList()))))
                        .append('\n');
            }
        }
        return sb.toString();
    }

    /** Quotes a CSV cell if needed (strategy texts contain commas). */
    static String csv(String s) {
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static String ms(Duration d) {
        return String.valueOf(d.toMillis());
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    // ------------------------------------------------------------------ JSON

    public String toJson() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("reportVersion", REPORT_VERSION);
        root.put("id", id);
        root.put("createdAt", createdAt.toString());
        root.put("kind", kind);
        root.put("scenario", scenario);
        ObjectNode config = root.putObject("configuration");
        configuration.forEach(config::put);
        ArrayNode seedArray = root.putArray("seeds");
        seeds.forEach(seedArray::add);
        ArrayNode noteArray = root.putArray("notes");
        notes.forEach(noteArray::add);
        ArrayNode strategies = root.putArray("strategies");
        for (StrategyResult r : results) {
            ObjectNode s = strategies.addObject();
            s.put("strategy", r.strategy());
            ObjectNode sum = s.putObject("summary");
            sum.put("meanDowntimeMs", r.meanDowntime().toMillis());
            sum.put("minDowntimeMs", r.minDowntime().toMillis());
            sum.put("maxDowntimeMs", r.maxDowntime().toMillis());
            sum.put("meanAvailability", r.meanAvailability());
            sum.put("meanFailures", r.meanFailures());
            sum.put("meanRestarts", r.meanRestarts());
            sum.put("meanWastedRestarts", r.meanWastedRestarts());
            sum.put("meanCrashLoopEntries", r.meanCrashLoopEntries());
            putOptional(sum, "mttrMs", r.mttr().map(Duration::toMillis));
            putOptional(sum, "medianRecoveryMs", r.medianRecovery().map(Duration::toMillis));
            if (r.recoverySuccessRate().isPresent()) {
                sum.put("recoverySuccessRate", r.recoverySuccessRate().get());
            } else {
                sum.putNull("recoverySuccessRate");
            }
            sum.put("meanInjected", r.meanInjected());
            ArrayNode runs = s.putArray("runs");
            for (RunMetrics m : r.runs()) {
                ObjectNode n = runs.addObject();
                n.put("seed", m.seed());
                n.put("observedMs", m.observed().toMillis());
                n.put("downtimeMs", m.downtime().toMillis());
                n.put("failures", m.failures());
                n.put("restarts", m.restarts());
                n.put("wastedRestarts", m.wastedRestarts());
                n.put("crashLoopEntries", m.crashLoopEntries());
                ArrayNode rec = n.putArray("recoveriesMs");
                m.recoveries().forEach(d -> rec.add(d.toMillis()));
                n.put("recoveredInWindow", m.recoveredInWindow());
                n.put("unrecovered", m.unrecovered());
                n.put("injected", m.injected());
            }
        }
        try {
            return MAPPER.writeValueAsString(root) + "\n";
        } catch (JacksonException e) {
            throw new IllegalStateException("cannot write report " + id, e);
        }
    }

    private static void putOptional(ObjectNode n, String field, Optional<Long> v) {
        if (v.isPresent()) {
            n.put(field, v.get());
        } else {
            n.putNull(field);
        }
    }

    /** Parses a report written by {@link #toJson}. */
    public static ComparisonReport fromJson(String json) throws IOException {
        try {
            JsonNode root = MAPPER.readTree(json);
            if ("scheduling".equals(root.path("kind").asText())) {
                throw new IOException("a scheduling report (from compare-schedulers), not a strategy comparison");
            }
            int version = root.path("reportVersion").asInt(-1);
            if (version < 1 || version > REPORT_VERSION) {
                throw new IOException("unsupported report version " + version + " (this ContainerCraft reads "
                        + REPORT_VERSION + ")");
            }
            Map<String, String> config = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = root.path("configuration").fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                config.put(e.getKey(), e.getValue().asText());
            }
            List<Long> seeds = new ArrayList<>();
            root.path("seeds").forEach(n -> seeds.add(n.asLong()));
            List<String> notes = new ArrayList<>();
            root.path("notes").forEach(n -> notes.add(n.asText()));
            List<StrategyResult> results = new ArrayList<>();
            for (JsonNode s : root.path("strategies")) {
                List<RunMetrics> runs = new ArrayList<>();
                for (JsonNode n : s.path("runs")) {
                    List<Duration> rec = new ArrayList<>();
                    n.path("recoveriesMs").forEach(d -> rec.add(Duration.ofMillis(d.asLong())));
                    runs.add(new RunMetrics(n.path("seed").asLong(), Duration.ofMillis(n.path("observedMs").asLong()),
                            Duration.ofMillis(n.path("downtimeMs").asLong()), n.path("failures").asInt(),
                            n.path("restarts").asInt(), n.path("wastedRestarts").asInt(),
                            n.path("crashLoopEntries").asInt(), rec, n.path("recoveredInWindow").asInt(),
                            n.path("unrecovered").asInt(), n.path("injected").asInt()));
                }
                results.add(new StrategyResult(s.path("strategy").asText(), runs));
            }
            return new ComparisonReport(root.path("id").asText(), Instant.parse(root.path("createdAt").asText()),
                    root.path("kind").asText(), root.path("scenario").asText(), config, seeds, results, notes);
        } catch (JacksonException | IllegalArgumentException | java.time.DateTimeException e) {
            throw new IOException("not a valid ContainerCraft report: " + e.getMessage(), e);
        }
    }

    public static ComparisonReport read(Path file) throws IOException {
        return fromJson(Files.readString(file, StandardCharsets.UTF_8));
    }

    /**
     * Writes {@code <id>.json}, {@code <id>.csv} and {@code <id>-runs.csv} into {@code dir}. Existing
     * report files are never overwritten.
     *
     * @return the three files
     */
    public List<Path> write(Path dir) throws IOException {
        Files.createDirectories(dir);
        List<Path> files = List.of(dir.resolve(id + ".json"), dir.resolve(id + ".csv"), dir.resolve(id + "-runs.csv"));
        for (Path f : files) {
            if (Files.exists(f)) {
                throw new IOException(f + " already exists; reports are never overwritten (choose another id)");
            }
        }
        Files.writeString(files.get(0), toJson(), StandardCharsets.UTF_8);
        Files.writeString(files.get(1), toCsv(), StandardCharsets.UTF_8);
        Files.writeString(files.get(2), runsCsv(), StandardCharsets.UTF_8);
        return files;
    }

    /** A file name that does not exist yet in {@code dir}: {@code base}, {@code base-2}, {@code base-3}, ... */
    public static String freeId(Path dir, String base) {
        String id = base;
        for (int k = 2; Files.exists(dir.resolve(id + ".json")); k++) {
            id = base + "-" + k;
        }
        return id;
    }
}
