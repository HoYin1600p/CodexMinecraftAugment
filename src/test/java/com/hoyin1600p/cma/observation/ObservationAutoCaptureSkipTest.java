package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObservationAutoCaptureSkipTest {
    @Test
    void skipsOnlyTheOriginalFiveCanonicalActions() {
        assertEquals(
                Set.of("observe.capture", "observe.status", "debug.snapshot", "profile.report", "wait"),
                ObservationService.AUTO_CAPTURE_SKIP_TYPES
        );

        assertFalse(ObservationService.shouldAutoCaptureAfter("observe.capture"));
        assertFalse(ObservationService.shouldAutoCaptureAfter("observe.status"));
        assertFalse(ObservationService.shouldAutoCaptureAfter("debug.snapshot"));
        assertFalse(ObservationService.shouldAutoCaptureAfter("profile.report"));
        assertFalse(ObservationService.shouldAutoCaptureAfter("wait"));
        assertFalse(ObservationService.shouldAutoCaptureAfter(null));

        assertTrue(ObservationService.shouldAutoCaptureAfter("observe.click"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("observe.click_text"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("observe.click_current"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("observe.heartbeat"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("wait.world"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("assert.screen"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("screen.inspect"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("state.full"));
        assertTrue(ObservationService.shouldAutoCaptureAfter("screenshot"));
    }
}
