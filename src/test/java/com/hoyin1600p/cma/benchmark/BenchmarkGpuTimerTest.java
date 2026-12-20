package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BenchmarkGpuTimerTest {
    @Test
    void beginWithoutOpenGlContextDisablesTimerWithNeutralReason() {
        BenchmarkGpuTimer timer = new BenchmarkGpuTimer();
        timer.begin(false);
        timer.frameStart(0L, "segment-a");
        timer.frameEnd();
        BenchmarkGpuTimer.Result result = timer.finish();

        assertFalse(result.supported());
        assertEquals("OpenGL context unavailable", result.unavailableReason());
        assertEquals(0, result.nanos().length);
        assertTrue(result.bySegment().isEmpty());
        assertTrue(result.byFrame().isEmpty());
    }

    @Test
    void beginWithoutOpenGlContextAcceptsCustomReason() {
        BenchmarkGpuTimer timer = new BenchmarkGpuTimer();
        timer.begin(false, "OpenGL context unavailable (Vulkan backend)");
        BenchmarkGpuTimer.Result result = timer.finish();

        assertFalse(result.supported());
        assertEquals("OpenGL context unavailable (Vulkan backend)", result.unavailableReason());
        assertEquals(0, result.nanos().length);
    }
}
