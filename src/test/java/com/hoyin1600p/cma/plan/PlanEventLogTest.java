package com.hoyin1600p.cma.plan;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanEventLogTest {
    @Test
    void supportsCursorsTruncationAndBlockingHeartbeatWaits() throws Exception {
        PlanEventLog log = new PlanEventLog(2);
        log.publish("one", Map.of());
        log.publish("two", Map.of());
        log.publish("three", Map.of());

        PlanEventLog.EventBatch retained = log.awaitAfter(0, 10, 0);
        assertTrue(retained.truncated());
        assertEquals(2, retained.events().size());
        assertEquals("two", retained.events().get(0).type());

        long cursor = retained.latestSequence();
        CompletableFuture<PlanEventLog.EventBatch> waiting = CompletableFuture.supplyAsync(
                () -> log.awaitAfter(cursor, 10, 2000));
        Thread.sleep(25L);
        log.publish("step.heartbeat", Map.of("elapsedTicks", 20));
        PlanEventLog.EventBatch heartbeat = waiting.get(1, TimeUnit.SECONDS);
        assertFalse(heartbeat.events().isEmpty());
        assertEquals("step.heartbeat", heartbeat.events().get(0).type());
    }
}
