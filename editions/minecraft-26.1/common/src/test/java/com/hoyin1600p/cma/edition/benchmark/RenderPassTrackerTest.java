package com.hoyin1600p.cma.edition.benchmark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderPassTrackerTest {
    @Test
    void guardsDoubleStartAndEndForCpuAndGpu() {
        EditionBenchmarkService.RenderPassTracker tracker = new EditionBenchmarkService.RenderPassTracker();
        tracker.resetRun();

        assertTrue(tracker.beginCpu(100L));
        assertFalse(tracker.beginCpu(200L));
        assertTrue(tracker.beginGpu());
        assertFalse(tracker.beginGpu());

        assertTrue(tracker.endGpu());
        assertFalse(tracker.endGpu());
        assertTrue(tracker.endCpu(350L));
        assertFalse(tracker.endCpu(400L));

        assertEquals(250L, tracker.consumeFrameCpuNanos());
        assertTrue(tracker.trialObserved());
        assertTrue(tracker.runObserved());
    }

    @Test
    void suppressesSkippedFrameAfterRenderPassObserved() {
        EditionBenchmarkService.RenderPassTracker tracker = new EditionBenchmarkService.RenderPassTracker();
        tracker.resetRun();

        // Before any render-pass observation, intervals still return 0L (stripped at finishTrial).
        assertEquals(0L, tracker.consumeFrameCpuNanos());

        // Frame 1 completes normally.
        assertTrue(tracker.beginCpu(1_000L));
        assertTrue(tracker.endCpu(5_000L));
        assertEquals(4_000L, tracker.consumeFrameCpuNanos());

        // Frame 2 is skipped (no endCpu): returns -1L so no spurious 0.00 ms CPU sample is emitted.
        assertEquals(-1L, tracker.consumeFrameCpuNanos());

        // Abandoned CPU pass closed on frame end also does not record a sample.
        assertTrue(tracker.beginCpu(10_000L));
        tracker.discardOpenCpu();
        assertEquals(-1L, tracker.consumeFrameCpuNanos());
    }

    @Test
    void resetsTrialObservationWithoutClearingRunObservation() {
        EditionBenchmarkService.RenderPassTracker tracker = new EditionBenchmarkService.RenderPassTracker();
        tracker.resetRun();

        assertTrue(tracker.beginCpu(10L));
        assertTrue(tracker.endCpu(30L));
        assertTrue(tracker.trialObserved());
        assertTrue(tracker.runObserved());

        tracker.beginTrial();
        assertFalse(tracker.trialObserved());
        assertTrue(tracker.runObserved());
        assertEquals(0L, tracker.consumeFrameCpuNanos());
    }

    @Test
    void closesOpenGpuQueryOnFrameEnd() {
        EditionBenchmarkService.RenderPassTracker tracker = new EditionBenchmarkService.RenderPassTracker();
        tracker.resetRun();

        assertFalse(tracker.closeOpenGpu());
        assertTrue(tracker.beginGpu());
        assertTrue(tracker.closeOpenGpu());
        assertFalse(tracker.endGpu());
    }

    @Test
    void beginGpuAloneDoesNotMarkTrialObservedOrDropFrames() {
        EditionBenchmarkService.RenderPassTracker tracker = new EditionBenchmarkService.RenderPassTracker();
        tracker.resetRun();

        assertTrue(tracker.beginGpu());
        assertTrue(tracker.endGpu());
        assertFalse(tracker.trialObserved());
        assertFalse(tracker.runObserved());
        assertEquals(0L, tracker.consumeFrameCpuNanos());
    }

    @Test
    void drainingFrameZeroPreventsStaleCpuLeakOnSkippedFrameOne() {
        EditionBenchmarkService.RenderPassTracker tracker = new EditionBenchmarkService.RenderPassTracker();
        tracker.resetRun();

        // Frame 0 finishes a render pass before Frame 1 initializes previousFrameStartNanos.
        assertTrue(tracker.beginCpu(100L));
        assertTrue(tracker.endCpu(600L));
        assertEquals(500L, tracker.consumeFrameCpuNanos());

        // Frame 1 skips rendering: must report -1L rather than Frame 0's 500L.
        assertEquals(-1L, tracker.consumeFrameCpuNanos());
    }
}
