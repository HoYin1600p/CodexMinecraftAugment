package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderedTextLogTest {
    @Test
    @SuppressWarnings("unchecked")
    void recordsOnlyInsideTheWindowAndTagsTooltips() {
        RenderedTextLog.arm();
        RenderedTextLog.text("before", 1, 1, 0xFFFFFF);
        assertFalse(RenderedTextLog.recording());
        RenderedTextLog.setRecording(true);
        RenderedTextLog.text("Label", 10, 5, 0xFF0000);
        RenderedTextLog.tooltipStart();
        RenderedTextLog.text("Hold Shift for details", 20.4, 40, 0xAAAAAA);
        RenderedTextLog.tooltipEnd();
        RenderedTextLog.item("minecraft:dirt", 4, 3, 30);
        RenderedTextLog.text("Label", 10, 5, 0xFF0000);
        RenderedTextLog.setRecording(false);
        Map<String, Object> data = RenderedTextLog.take(true);
        assertEquals("complete", data.get("textCapture"));
        List<Map<String, Object>> text = (List<Map<String, Object>>) data.get("text");
        assertEquals(3, text.size());
        assertEquals("Label", text.get(0).get("text"));
        assertEquals("item", text.get(1).get("source"));
        assertEquals("minecraft:dirt x4", text.get(1).get("text"));
        assertEquals("tooltip", text.get(2).get("source"));
        assertEquals(20, text.get(2).get("x"));
        assertEquals(0xAAAAAA, text.get(2).get("color"));
        assertFalse(RenderedTextLog.recording());
    }

    @Test
    @SuppressWarnings("unchecked")
    void frameCaptureKeepsOnlyTheScreenDrawScopeAndCountsScreenFrames() {
        RenderedTextLog.armFrames(2);
        assertFalse(RenderedTextLog.recording());
        RenderedTextLog.frameStart();
        assertTrue(RenderedTextLog.recording());
        RenderedTextLog.text("hud text", 1, 1, 0);
        RenderedTextLog.item("minecraft:apple", 1, 2, 2);
        RenderedTextLog.screenStart();
        RenderedTextLog.text("Screen label", 10, 5, 0xFFFFFF);
        RenderedTextLog.item("minecraft:dirt", 2, 30, 30);
        RenderedTextLog.screenEnd();
        RenderedTextLog.frameEnd();
        assertFalse(RenderedTextLog.recording());
        assertFalse(RenderedTextLog.framesComplete());
        RenderedTextLog.frameStart();
        RenderedTextLog.text("no screen this frame", 3, 3, 0);
        RenderedTextLog.frameEnd();
        assertEquals(1, RenderedTextLog.framesRecorded(), "a frame without a screen draw is not counted");
        RenderedTextLog.frameStart();
        RenderedTextLog.screenStart();
        RenderedTextLog.text("Screen label", 10, 5, 0xFFFFFF);
        RenderedTextLog.screenEnd();
        RenderedTextLog.frameEnd();
        assertTrue(RenderedTextLog.framesComplete());
        RenderedTextLog.frameStart();
        assertFalse(RenderedTextLog.recording(), "no recording after the requested frames");
        Map<String, Object> data = RenderedTextLog.take(true);
        assertEquals("complete", data.get("textCapture"));
        List<Map<String, Object>> text = (List<Map<String, Object>>) data.get("text");
        assertEquals(2, text.size());
        assertEquals("Screen label", text.get(0).get("text"));
        assertEquals("minecraft:dirt x2", text.get(1).get("text"));
        assertFalse(RenderedTextLog.framesComplete());
    }

    @Test
    void reportsMissingFramesAndFontCalls() {
        RenderedTextLog.arm();
        assertEquals("no_frame", RenderedTextLog.take(false).get("textCapture"));
        RenderedTextLog.arm();
        RenderedTextLog.setRecording(true);
        assertEquals("no_font_calls", RenderedTextLog.take(true).get("textCapture"));
        RenderedTextLog.setRecording(true);
        assertFalse(RenderedTextLog.recording(), "cancel disarms the log");
        RenderedTextLog.arm();
        RenderedTextLog.setRecording(true);
        for (int index = 0; index < RenderedTextLog.MAX_ENTRIES + 5; index++) {
            RenderedTextLog.text("row " + index, index, index, 0);
        }
        Map<String, Object> data = RenderedTextLog.take(true);
        assertEquals("truncated", data.get("textCapture"));
        assertTrue(((List<?>) data.get("text")).size() == RenderedTextLog.MAX_ENTRIES);
    }
}
