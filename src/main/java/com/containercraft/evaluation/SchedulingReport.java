package com.containercraft.evaluation;

import com.containercraft.simulation.SchedulerComparison;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * Scheduling metrics of {@code compare-schedulers}, possibly over several seeds, as CSV and JSON
 * (spec Module K "scheduling metrics" and section 25). One row per seed and scheduler. Utilization
 * and imbalance are simulated estimates from resource requests; the latency is measured time of the
 * scheduler's placement code on this machine, so it differs a little between runs.
 *
 * @param id            report id (file name)
 * @param createdAt     real time the report was made
 * @param configuration settings (nodes, requests, seeds)
 * @param rows          one row per seed and scheduler, in run order
 */
public record SchedulingReport(String id, Instant createdAt, Map<String, String> configuration, List<Row> rows) {

    /** The scheduling metrics of one scheduler on one seed. */
    public record Row(long seed, String scheduler, int requested, int placed, double placementSuccessRate,
                      double meanCpuUtilization, double meanMemoryUtilization, double loadImbalance,
                      double loadSpread, double avgSchedulingMicros) {

        public static Row of(long seed, SchedulerComparison.Result r) {
            return new Row(seed, r.scheduler(), r.requested(), r.placed(), r.successRate(), r.meanCpuUtilization(),
                    r.meanMemoryUtilization(), r.loadImbalance(), r.loadSpread(), r.avgSchedulingMicros());
        }
    }

    private static final ObjectMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT)
            .defaultPrettyPrinter(ComparisonReport.LF_PRINTER).build();

    public SchedulingReport {
        if (id == null || !id.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("report id may use letters, digits, '.', '_' and '-' only: " + id);
        }
        configuration = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(configuration));
        rows = List.copyOf(rows);
    }

    /** Scheduler names in first-seen order. */
    public List<String> schedulers() {
        return rows.stream().map(Row::scheduler).distinct().toList();
    }

    public List<Row> rowsOf(String scheduler) {
        return rows.stream().filter(r -> r.scheduler().equals(scheduler)).toList();
    }

    /** {mean, min, max} of a metric for one scheduler over all seeds. */
    public double[] stats(String scheduler, ToDoubleFunction<Row> metric) {
        double[] v = rowsOf(scheduler).stream().mapToDouble(metric).toArray();
        double sum = 0;
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (double x : v) {
            sum += x;
            min = Math.min(min, x);
            max = Math.max(max, x);
        }
        return new double[]{v.length == 0 ? 0 : sum / v.length, min, max};
    }

    /** Summary table: means over the seeds, with min-max of the imbalance. */
    public String format() {
        StringBuilder b = new StringBuilder();
        long seeds = rows.stream().map(Row::seed).distinct().count();
        b.append(String.format(Locale.ROOT, "summary over %d seed(s):%n", seeds));
        b.append(String.format(Locale.ROOT, "%-13s %9s %8s %8s %10s %17s %10s%n", "SCHEDULER", "SUCCESS", "CPU-USE",
                "MEM-USE", "IMBALANCE", "(MIN-MAX)", "TIME/DEC"));
        for (String s : schedulers()) {
            double[] imb = stats(s, Row::loadImbalance);
            b.append(String.format(Locale.ROOT, "%-13s %8.1f%% %7.1f%% %7.1f%% %10.3f %17s %8.2fus%n", s,
                    stats(s, Row::placementSuccessRate)[0] * 100, stats(s, Row::meanCpuUtilization)[0] * 100,
                    stats(s, Row::meanMemoryUtilization)[0] * 100, imb[0],
                    String.format(Locale.ROOT, "(%.3f-%.3f)", imb[1], imb[2]), stats(s, Row::avgSchedulingMicros)[0]));
        }
        b.append("Means over the seeds. CPU-USE/MEM-USE: average over the nodes of each node's own use (requested / its\n")
                .append("capacity); nodes differ in size, so packing small nodes raises it even when the same total is placed.\n")
                .append("CPU/memory use and imbalance are simulated estimates; TIME/DEC is measured.\n");
        return b.toString();
    }

    public String toCsv() {
        StringBuilder sb = new StringBuilder("report,seed,scheduler,requested,placed,placement_success_rate,"
                + "mean_cpu_utilization,mean_memory_utilization,load_imbalance,load_spread,avg_scheduling_micros\n");
        for (Row r : rows) {
            sb.append(String.format(Locale.ROOT, "%s,%d,%s,%d,%d,%.4f,%.4f,%.4f,%.4f,%.4f,%.3f\n", ComparisonReport.csv(id),
                    r.seed(), r.scheduler(), r.requested(), r.placed(), r.placementSuccessRate(), r.meanCpuUtilization(),
                    r.meanMemoryUtilization(), r.loadImbalance(), r.loadSpread(), r.avgSchedulingMicros()));
        }
        return sb.toString();
    }

    public String toJson() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("reportVersion", 1);
        root.put("id", id);
        root.put("kind", "scheduling");
        root.put("createdAt", createdAt.toString());
        root.put("note", "utilization and imbalance are simulated estimates from resource requests; "
                + "latency is measured time of the placement code");
        ObjectNode config = root.putObject("configuration");
        configuration.forEach(config::put);
        ArrayNode arr = root.putArray("rows");
        for (Row r : rows) {
            ObjectNode n = arr.addObject();
            n.put("seed", r.seed());
            n.put("scheduler", r.scheduler());
            n.put("requested", r.requested());
            n.put("placed", r.placed());
            n.put("placementSuccessRate", r.placementSuccessRate());
            n.put("meanCpuUtilization", r.meanCpuUtilization());
            n.put("meanMemoryUtilization", r.meanMemoryUtilization());
            n.put("loadImbalance", r.loadImbalance());
            n.put("loadSpread", r.loadSpread());
            n.put("avgSchedulingMicros", r.avgSchedulingMicros());
        }
        try {
            return MAPPER.writeValueAsString(root) + "\n";
        } catch (JacksonException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads a report written by {@link #toJson}. */
    public static SchedulingReport fromJson(String json) throws IOException {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!"scheduling".equals(root.path("kind").asText())) {
                throw new IOException("not a scheduling report");
            }
            Map<String, String> config = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = root.path("configuration").fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                config.put(e.getKey(), e.getValue().asText());
            }
            List<Row> rows = new ArrayList<>();
            for (JsonNode n : root.path("rows")) {
                rows.add(new Row(n.path("seed").asLong(), n.path("scheduler").asText(), n.path("requested").asInt(),
                        n.path("placed").asInt(), n.path("placementSuccessRate").asDouble(),
                        n.path("meanCpuUtilization").asDouble(), n.path("meanMemoryUtilization").asDouble(),
                        n.path("loadImbalance").asDouble(), n.path("loadSpread").asDouble(),
                        n.path("avgSchedulingMicros").asDouble()));
            }
            return new SchedulingReport(root.path("id").asText(), Instant.parse(root.path("createdAt").asText()),
                    config, rows);
        } catch (JacksonException | IllegalArgumentException | java.time.DateTimeException e) {
            throw new IOException("not a valid scheduling report: " + e.getMessage(), e);
        }
    }

    public static SchedulingReport read(Path file) throws IOException {
        return fromJson(Files.readString(file, StandardCharsets.UTF_8));
    }

    /** True if the JSON file is a scheduling report (rather than a strategy comparison). */
    public static boolean isSchedulingReport(Path file) throws IOException {
        try {
            return "scheduling".equals(MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8)).path("kind").asText());
        } catch (JacksonException e) {
            return false;
        }
    }

    /** Writes {@code <id>.json} and {@code <id>.csv}; never overwrites. */
    public List<Path> write(Path dir) throws IOException {
        Files.createDirectories(dir);
        List<Path> files = List.of(dir.resolve(id + ".json"), dir.resolve(id + ".csv"));
        for (Path f : files) {
            if (Files.exists(f)) {
                throw new IOException(f + " already exists; reports are never overwritten");
            }
        }
        Files.writeString(files.get(0), toJson(), StandardCharsets.UTF_8);
        Files.writeString(files.get(1), toCsv(), StandardCharsets.UTF_8);
        return files;
    }
}
