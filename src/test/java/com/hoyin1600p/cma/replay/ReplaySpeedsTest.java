package com.hoyin1600p.cma.replay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplaySpeedsTest {
    private static final int OVERLAY_STEPS = 37;

    @Test
    void mapsSliderIndicesLikeTheReplayOverlay() {
        assertEquals(0.1, ReplaySpeeds.speedForIndex(0), 1e-12);
        assertEquals(0.9, ReplaySpeeds.speedForIndex(8), 1e-12);
        assertEquals(1.0, ReplaySpeeds.speedForIndex(9), 1e-12);
        assertEquals(1.25, ReplaySpeeds.speedForIndex(10), 1e-12);
        assertEquals(7.75, ReplaySpeeds.speedForIndex(OVERLAY_STEPS - 1), 1e-12);
    }

    @Test
    void findsTheSliderIndexForEverySpeedStep() {
        for (int index = 0; index < OVERLAY_STEPS; index++) {
            assertEquals(index, ReplaySpeeds.indexForSpeed(ReplaySpeeds.speedForIndex(index), OVERLAY_STEPS));
        }
        assertEquals(13, ReplaySpeeds.indexForSpeed(2.0, OVERLAY_STEPS));
    }

    @Test
    void rejectsSpeedsBetweenSliderStepsAndListsTheValidOnes() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> ReplaySpeeds.indexForSpeed(1.1, OVERLAY_STEPS));
        assertTrue(failure.getMessage().contains("valid speeds"), failure.getMessage());
        assertThrows(IllegalArgumentException.class, () -> ReplaySpeeds.indexForSpeed(0, OVERLAY_STEPS));
        assertThrows(IllegalArgumentException.class, () -> ReplaySpeeds.indexForSpeed(8.0, OVERLAY_STEPS));
    }
}
