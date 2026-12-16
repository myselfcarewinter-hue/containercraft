package com.containercraft.util;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdGeneratorTest {

    @Test
    void instanceIdsAreSequentialPerWorkload() {
        IdGenerator ids = new IdGenerator();
        assertEquals("api-1", ids.nextInstanceId("api"));
        assertEquals("api-2", ids.nextInstanceId("api"));
        assertEquals("worker-1", ids.nextInstanceId("worker"));
    }

    @Test
    void concurrentCallsNeverProduceDuplicates() throws InterruptedException {
        IdGenerator ids = new IdGenerator();
        Set<String> seen = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 1000; i++) {
            pool.execute(() -> seen.add(ids.nextInstanceId("svc")));
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(1000, seen.size());
    }

    @Test
    void ensureAboveContinuesAfterSavedCounter() {
        IdGenerator ids = new IdGenerator();
        ids.ensureAbove("api", 7);
        ids.ensureAbove("api", 3);          // never goes backwards
        assertEquals("api-8", ids.nextInstanceId("api"));
        assertEquals(java.util.Map.of("api", 8L), ids.snapshot());
    }
}
