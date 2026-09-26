package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderedTextRecorderTest {
    private static RenderedTextRecorder.Capture capture(boolean truncated, int fontCalls) {
        return new RenderedTextRecorder.Capture(
                List.of(new RenderedTextRecorder.Entry("font", "Crafting", 97, 8, 0x404040)), 1, truncated, fontCalls);
    }

    @Test
    void reportsCaptureStatus() {
        assertEquals("complete", RenderedTextRecorder.data(capture(false, 3), true).get("textCapture"));
        assertEquals("truncated", RenderedTextRecorder.data(capture(true, 3), true).get("textCapture"));
        assertEquals("no_font_calls", RenderedTextRecorder.data(capture(false, 0), true).get("textCapture"));
        assertEquals("no_frame", RenderedTextRecorder.data(capture(false, 3), false).get("textCapture"));
    }

    @Test
    void armsBoundedFramesAndIsIdleByDefault() {
        RenderedTextRecorder.cancel();
        assertFalse(RenderedTextRecorder.recording());
        RenderedTextRecorder.arm(9);
        assertFalse(RenderedTextRecorder.complete());
        for (int frame = 0; frame < 5; frame++) {
            RenderedTextRecorder.screenDrawStart();
            assertTrue(RenderedTextRecorder.recording());
            RenderedTextRecorder.screenDrawEnd();
        }
        assertTrue(RenderedTextRecorder.complete());
        RenderedTextRecorder.screenDrawStart();
        assertFalse(RenderedTextRecorder.recording());
        assertEquals(5, RenderedTextRecorder.take().framesRecorded());
    }
}
