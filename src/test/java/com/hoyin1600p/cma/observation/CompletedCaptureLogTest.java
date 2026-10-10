package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompletedCaptureLogTest {
    private static ObservationService.CompletedCapture capture(long frameId, ObservationService.CaptureSource source, String... reasons) {
        return new ObservationService.CompletedCapture(frameId, source, List.of(reasons), "history/" + frameId + ".jpg");
    }

    @Test
    void automaticWorldFramesDoNotAnswerAWindowRequest() {
        CompletedCaptureLog log = new CompletedCaptureLog(8);
        log.record(capture(11, ObservationService.CaptureSource.WORLD, "hitch_120ms"));
        log.record(capture(12, ObservationService.CaptureSource.WORLD, "hitch_95ms", "my shot"));
        assertTrue(log.firstAfter(10, ObservationService.CaptureSource.WINDOW, "my shot").isEmpty());
        log.record(capture(13, ObservationService.CaptureSource.WINDOW, "my shot"));
        assertEquals(13, log.firstAfter(10, ObservationService.CaptureSource.WINDOW, "my shot").orElseThrow().frameId());
    }

    @Test
    void framesFromBeforeTheRequestAreIgnored() {
        CompletedCaptureLog log = new CompletedCaptureLog(8);
        log.record(capture(5, ObservationService.CaptureSource.WINDOW, "my shot"));
        assertTrue(log.firstAfter(5, ObservationService.CaptureSource.WINDOW, "my shot").isEmpty());
    }

    @Test
    void keepsOnlyTheNewestFrames() {
        CompletedCaptureLog log = new CompletedCaptureLog(2);
        log.record(capture(1, ObservationService.CaptureSource.WORLD, "a"));
        log.record(capture(2, ObservationService.CaptureSource.WORLD, "b"));
        log.record(capture(3, ObservationService.CaptureSource.WORLD, "c"));
        assertTrue(log.firstAfter(0, ObservationService.CaptureSource.WORLD, "a").isEmpty());
        assertEquals(3, log.firstAfter(0, ObservationService.CaptureSource.WORLD, "c").orElseThrow().frameId());
        assertThrows(IllegalArgumentException.class, () -> new CompletedCaptureLog(0));
    }

    @Test
    void reasonsAreNormalizedLikeTheQueue() {
        assertEquals("requested", ObservationService.normalizeReason("  "));
        assertEquals("shot", ObservationService.normalizeReason(" shot "));
        assertEquals(96, ObservationService.normalizeReason("x".repeat(200)).length());
    }
}
