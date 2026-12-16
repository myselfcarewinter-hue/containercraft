package com.containercraft.simulation;

import com.containercraft.cli.SimulationCli;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SchedulerComparisonTest {

    @Test
    void requestsAreRepeatableForTheSameSeed() {
        assertEquals(SchedulerComparison.randomRequests(50, 9), SchedulerComparison.randomRequests(50, 9));
        assertNotEquals(SchedulerComparison.randomRequests(50, 9), SchedulerComparison.randomRequests(50, 10));
    }

    @Test
    void everySchedulerSeesTheSameRequestsAndNumbersAddUp() {
        var nodes = Simulation.defaultNodes(4);
        var reqs = SchedulerComparison.randomRequests(40, 42);
        List<SchedulerComparison.Result> results = SchedulerComparison.compareAll(nodes, reqs);
        assertEquals(List.of("round-robin", "least-loaded", "bin-packing"),
                results.stream().map(SchedulerComparison.Result::scheduler).toList());
        for (SchedulerComparison.Result r : results) {
            assertEquals(40, r.requested());
            assertTrue(r.placed() > 0 && r.placed() <= 40);
            assertEquals((double) r.placed() / 40, r.successRate(), 1e-9);
            assertTrue(r.meanCpuUtilization() <= 1.0 && r.meanMemoryUtilization() <= 1.0, "capacity is a hard limit");
            assertTrue(r.loadImbalance() >= 0 && r.loadSpread() >= 0);
        }
        // The templates themselves are never changed.
        nodes.forEach(n -> assertEquals(0, n.instanceCount()));
        // Placements are deterministic (only the timing column may differ between runs).
        List<SchedulerComparison.Result> again = SchedulerComparison.compareAll(nodes, reqs);
        for (int i = 0; i < results.size(); i++) {
            assertEquals(results.get(i).placed(), again.get(i).placed());
            assertEquals(results.get(i).nodes(), again.get(i).nodes());
        }
    }

    @Test
    void compareSchedulersCommandPrintsATableAndRejectsBadOptions() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = SimulationCli.compareSchedulers(new String[]{"--requests", "20", "--seed", "1"},
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        String text = out.toString(StandardCharsets.UTF_8);
        assertEquals(0, code);
        assertTrue(text.contains("SCHEDULER") && text.contains("bin-packing") && text.contains("simulated estimates"));

        int bad = SimulationCli.compareSchedulers(new String[]{"--nodes", "0"},
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(2, bad);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("--nodes must be at least 1"));
    }

    @Test
    void simulateCommandIsRepeatableApartFromRealTime() {
        String a = simulate("--seed", "5", "--duration", "3m", "--failure", "random:mttf=30s");
        String b = simulate("--seed", "5", "--duration", "3m", "--failure", "random:mttf=30s");
        assertEquals(withoutRealTime(a), withoutRealTime(b));
        assertTrue(a.contains("timeline (first"));
        assertTrue(a.contains("svc-1-1"));
        assertTrue(a.contains("not measurements"));
    }

    @Test
    void simulateCommandRejectsBadInput() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8);
        PrintStream o = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        assertEquals(2, SimulationCli.simulate(new String[]{"--scheduler", "magic"}, o, e));
        assertEquals(2, SimulationCli.simulate(new String[]{"--strategy", "sometimes"}, o, e));
        assertEquals(2, SimulationCli.simulate(new String[]{"--failure", "meteor"}, o, e));
        assertEquals(2, SimulationCli.simulate(new String[]{"--duration"}, o, e));
        String text = err.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("unknown scheduler 'magic'"), text);
        assertTrue(text.contains("unknown restart strategy"), text);
        assertTrue(text.contains("--duration needs a value"), text);
    }

    private static String simulate(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = SimulationCli.simulate(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertEquals(0, code);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String withoutRealTime(String s) {
        return s.replaceAll("real time \\d+ ms", "real time X ms");
    }
}
