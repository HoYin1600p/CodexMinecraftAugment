package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameHealthTest {
    @Test
    void recordsOnlyFreshFramesAndRetainsSlowFramesBetweenTicks() {
        FrameHealth health = new FrameHealth();
        health.frameCompleted(1_000_000);
        health.frameCompleted(17_000_000);
        health.frameCompleted(117_000_000);
        health.frameCompleted(133_000_000);
        var samples = health.samplesAfter(0);
        assertEquals(3, samples.size());
        assertEquals(100.0, samples.get(1).milliseconds());
        assertEquals(16.0, health.sample().milliseconds());
        assertTrue(health.samplesAfter(health.sample().sequence()).isEmpty());
    }

    @Test
    void flagsUnchangingImagesOnlyWhenThePoseChanges() {
        FrameHealth health = new FrameHealth();
        health.observation("scene-a", "pose-1");
        health.observation("scene-a", "pose-1");
        assertEquals(0, health.frozenObservations());
        health.observation("scene-a", "pose-2");
        health.observation("scene-a", "pose-3");
        assertEquals(2, health.frozenObservations());
        health.observation("scene-b", "pose-4");
        assertEquals(0, health.frozenObservations());
    }

    @Test
    void boundsFrameHistoryAndClearsWorldEvidence() {
        FrameHealth health = new FrameHealth();
        for (long index = 1; index <= 1300; index++) health.frameCompleted(index * 1_000_000);
        assertEquals(1200, health.samplesAfter(0).size());
        health.observation("same", "first");
        health.observation("same", "second");
        health.resetScene();
        assertEquals(0, health.frozenObservations());
        health.observation("same", "third");
        assertEquals(0, health.frozenObservations());
    }

    @Test
    void poseFingerprintIgnoresSubpixelJitterAndAbsentPlayerCoordinates() {
        assertEquals(FrameHealth.pose(true, "overworld", 1, 2, 3, 20, 30),
                FrameHealth.pose(true, "overworld", 1.0001, 2, 3, 20.001F, 30));
        assertEquals("none", FrameHealth.pose(false, "overworld", 1, 2, 3, 20, 30));
    }
}
