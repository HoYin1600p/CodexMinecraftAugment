package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BenchmarkGpuTimerTest {
    @Test
    void beginWithoutOpenGlContextDisablesTimerCleanly() {
        BenchmarkGpuTimer timer = new BenchmarkGpuTimer();
        timer.begin(false);
        timer.frameStart(0L, "segment-a");
        timer.frameEnd();
        BenchmarkGpuTimer.Result result = timer.finish();

        assertFalse(result.supported());
        assertTrue(result.unavailableReason().toLowerCase(java.util.Locale.ROOT).contains("vulkan"));
        assertEquals(0, result.nanos().length);
        assertTrue(result.bySegment().isEmpty());
        assertTrue(result.byFrame().isEmpty());
    }
}
