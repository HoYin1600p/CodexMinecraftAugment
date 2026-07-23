package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeEventLogTest {
    @Test
    void reportsTruncationWhenCursorFallsBehindHistory() {
        BridgeEventLog log = new BridgeEventLog(2);
        log.publish("one", Map.of());
        log.publish("two", Map.of());
        log.publish("three", Map.of());

        BridgeEventLog.EventBatch batch = log.awaitAfter(0, 10, 0);

        assertTrue(batch.truncated());
        assertEquals(2, batch.oldestSequence());
        assertEquals(3, batch.latestSequence());
        assertEquals(2, batch.events().size());
    }

    @Test
    void wakesWaitingReaderWhenEventIsPublished() {
        BridgeEventLog log = new BridgeEventLog(16);

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            CompletableFuture<BridgeEventLog.EventBatch> waiting = CompletableFuture.supplyAsync(
                    () -> log.awaitAfter(0, 16, 1500)
            );
            Thread.sleep(50L);
            log.publish("control.completed", Map.of("status", "SUCCEEDED"));
            BridgeEventLog.EventBatch batch = waiting.join();

            assertFalse(batch.truncated());
            assertEquals(1, batch.events().size());
            assertEquals("control.completed", batch.events().get(0).type());
        });
    }
}
