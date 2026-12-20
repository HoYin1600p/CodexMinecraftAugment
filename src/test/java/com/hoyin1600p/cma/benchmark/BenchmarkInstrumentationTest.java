package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BenchmarkInstrumentationTest {
    @AfterEach
    void stopInstrumentation() {
        BenchmarkInstrumentation.setActive(false);
    }

    @Test
    void remainsDormantUntilActivatedAndProducesNonnegativeDeltas() {
        BenchmarkInstrumentation.setActive(false);
        BenchmarkInstrumentation.Snapshot dormant = BenchmarkInstrumentation.snapshot();
        BenchmarkInstrumentation.packetInbound();
        assertEquals(dormant.inboundPackets(), BenchmarkInstrumentation.snapshot().inboundPackets());

        BenchmarkInstrumentation.setActive(true);
        BenchmarkInstrumentation.Snapshot start = BenchmarkInstrumentation.snapshot();
        BenchmarkInstrumentation.packetInbound();
        BenchmarkInstrumentation.packetOutbound();
        BenchmarkInstrumentation.meshScheduled();
        BenchmarkInstrumentation.uploadQueued();
        BenchmarkInstrumentation.uploadCompleted();

        BenchmarkInstrumentation.Snapshot delta = BenchmarkInstrumentation.snapshot().delta(start);
        assertEquals(1L, delta.inboundPackets());
        assertEquals(1L, delta.outboundPackets());
        assertEquals(1L, delta.meshScheduled());
        assertEquals(1L, delta.uploadsQueued());
        assertEquals(1L, delta.uploadsCompleted());
        Map<String, Object> values = delta.asMap();
        assertTrue(values.containsKey("chunkPacketProcessingMs"));
        assertFalse(values.containsKey("networkBytes"));
    }

    @Test
    void tracksTranslucentAndSolidRenderLayersViaBooleanFlag() {
        BenchmarkInstrumentation.setActive(true);
        BenchmarkInstrumentation.Snapshot start = BenchmarkInstrumentation.snapshot();

        BenchmarkInstrumentation.renderLayerStart(true);
        BenchmarkInstrumentation.renderLayerEnd();
        BenchmarkInstrumentation.renderLayerStart(false);
        BenchmarkInstrumentation.renderLayerEnd();
        BenchmarkInstrumentation.renderLayerStart(false);
        BenchmarkInstrumentation.renderLayerEnd();

        BenchmarkInstrumentation.Snapshot delta = BenchmarkInstrumentation.snapshot().delta(start);
        assertEquals(1L, delta.translucentLayerCalls());
        assertEquals(2L, delta.solidLayerCalls());
    }
}
