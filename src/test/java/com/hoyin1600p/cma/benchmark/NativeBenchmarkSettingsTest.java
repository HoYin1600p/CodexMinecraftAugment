package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class NativeBenchmarkSettingsTest {
    @Test
    void updatesOnlyRequestedSessionSettings() {
        NativeBenchmarkService.Settings updated = NativeBenchmarkService.Settings.defaults().updated(Map.of(
                "speed", 18.5D,
                "preloadRuns", 1,
                "frameCsv", false,
                "reportScreenshots", false,
                "speedLadder", List.of(12.0D, 24.0D, 48.0D),
                "renderDistanceLadder", List.of(16, 32),
                "factoryState", "kinetic",
                "worldSnapshotId", "factory-clone-a",
                "hitchThresholdMs", 50.0D,
                "maxHitches", 250
        ));

        assertEquals(18.5D, updated.speed());
        assertEquals(1, updated.preloadRuns());
        assertEquals(200, updated.warmupTicks());
        assertEquals(false, updated.frameCsv());
        assertEquals(false, updated.reportScreenshots());
        assertEquals(List.of(12.0D, 24.0D, 48.0D), updated.speedLadder());
        assertEquals(List.of(16, 32), updated.renderDistanceLadder());
        assertEquals("kinetic", updated.factoryState());
        assertEquals("factory-clone-a", updated.worldSnapshotId());
        assertEquals(50.0D, updated.hitchThresholdMs());
        assertEquals(250, updated.maxHitches());
    }

    @Test
    void rejectsUnknownOrOutOfRangeSettings() {
        assertThrows(IllegalArgumentException.class,
                () -> NativeBenchmarkService.Settings.defaults().updated(Map.of("mystery", 1)));
        assertThrows(IllegalArgumentException.class,
                () -> NativeBenchmarkService.Settings.defaults().updated(Map.of("speed", 0.01D)));
        assertThrows(IllegalArgumentException.class,
                () -> NativeBenchmarkService.Settings.defaults().updated(Map.of("factoryState", "invented")));
        assertThrows(IllegalArgumentException.class,
                () -> NativeBenchmarkService.Settings.defaults().updated(Map.of("speedLadder", List.of(12.0D, 999.0D))));
    }
}
