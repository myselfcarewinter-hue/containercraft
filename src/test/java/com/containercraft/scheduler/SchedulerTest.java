package com.containercraft.scheduler;

import com.containercraft.config.ResourceConfig;
import com.containercraft.model.WorkerNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SchedulerTest {

    private static final ResourceConfig SMALL = new ResourceConfig(500, 512);

    private static List<WorkerNode> threeNodes() {
        return List.of(new WorkerNode("n1", 2000, 2048),
                new WorkerNode("n2", 2000, 2048),
                new WorkerNode("n3", 2000, 2048));
    }

    private static String pick(Scheduler s, List<WorkerNode> nodes, ResourceConfig r, String id) {
        Optional<WorkerNode> n = s.select(nodes, r);
        n.ifPresent(node -> node.place(id, r));
        return n.map(WorkerNode::id).orElse("none");
    }

    @Test
    void workerNodeTracksEstimatedUsageAndRefusesWhatDoesNotFit() {
        WorkerNode n = new WorkerNode("n", 1000, 1024);
        n.place("a", new ResourceConfig(600, 256));
        assertEquals(400, n.availableCpu());
        assertEquals(768, n.availableMemory());
        assertEquals(0.6, n.load(), 1e-9);
        assertFalse(n.canFit(new ResourceConfig(500, 100)));       // CPU too much
        assertThrows(IllegalStateException.class, () -> n.place("b", new ResourceConfig(500, 100)));
        assertThrows(IllegalStateException.class, () -> n.place("a", new ResourceConfig(100, 100)));
        assertTrue(n.release("a"));
        assertFalse(n.release("a"));
        assertEquals(0, n.usedCpu());
        n.setHealthy(false);
        assertFalse(n.canFit(new ResourceConfig(1, 1)), "unhealthy nodes take nothing");
    }

    @Test
    void roundRobinTakesTurnsAndSkipsNodesThatCannotFit() {
        List<WorkerNode> nodes = threeNodes();
        Scheduler rr = new RoundRobinScheduler();
        assertEquals("n1", pick(rr, nodes, SMALL, "a"));
        assertEquals("n2", pick(rr, nodes, SMALL, "b"));
        assertEquals("n3", pick(rr, nodes, SMALL, "c"));
        assertEquals("n1", pick(rr, nodes, SMALL, "d"));
        nodes.get(1).setHealthy(false);
        assertEquals("n3", pick(rr, nodes, SMALL, "e"), "n2 is unhealthy and skipped");
        assertEquals("n1", pick(rr, nodes, SMALL, "f"));
    }

    @Test
    void leastLoadedPicksTheEmptiestNodeFirstNodeOnTies() {
        List<WorkerNode> nodes = threeNodes();
        nodes.get(0).place("x", new ResourceConfig(1500, 512));    // n1 75 % CPU
        nodes.get(1).place("y", new ResourceConfig(200, 1024));    // n2 50 % memory
        Scheduler ll = new LeastLoadedScheduler();
        assertEquals("n3", pick(ll, nodes, SMALL, "a"));           // n3 empty
        assertEquals("n3", pick(ll, nodes, SMALL, "b"));           // n3 25 % < n2 50 %
        assertEquals("n2", pick(ll, nodes, SMALL, "c"));           // tie n2 50 % vs n3 50 %: first wins
    }

    @Test
    void binPackingFillsTheTightestNodeThatStillFits() {
        List<WorkerNode> nodes = threeNodes();
        nodes.get(1).place("x", new ResourceConfig(1000, 1024));   // n2 half full
        Scheduler bp = new BinPackingScheduler();
        assertEquals("n2", pick(bp, nodes, SMALL, "a"));
        assertEquals("n2", pick(bp, nodes, SMALL, "b"));           // n2 now full
        assertEquals("n1", pick(bp, nodes, SMALL, "c"));           // tie between empty n1 and n3
        // A large request still fits on the untouched node n3.
        assertEquals("n3", pick(bp, nodes, new ResourceConfig(2000, 2048), "big"));
    }

    @Test
    void everySchedulerReportsWhenNothingFits() {
        for (String name : SchedulerFactory.NAMES) {
            List<WorkerNode> nodes = threeNodes();
            Scheduler s = SchedulerFactory.create(name);
            assertEquals(name, s.name());
            assertTrue(s.select(nodes, new ResourceConfig(2500, 100)).isEmpty(), name);
            nodes.forEach(n -> n.setHealthy(false));
            assertTrue(s.select(nodes, SMALL).isEmpty(), name);
        }
    }

    @Test
    void factoryRejectsUnknownNamesAndListsValidOnes() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SchedulerFactory.create("random"));
        assertTrue(e.getMessage().contains("bin-packing"));
        assertNotSame(SchedulerFactory.create("round-robin"), SchedulerFactory.create("round-robin"));
    }
}
