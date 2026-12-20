package com.hoyin1600p.cma.edition.benchmark;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditionBenchmarkGuardTest {
    @Test
    void deterministicDefaultsMatchRootContract() {
        EditionBenchmarkGuard.Requirements requirements = EditionBenchmarkGuard.Requirements.deterministic();

        assertEquals("minecraft:overworld", requirements.expectedDimension());
        assertEquals(32, requirements.expectedRenderDistance());
        assertEquals(6000, requirements.expectedTimeOfDay());
        assertEquals(20, requirements.timeTolerance());
        assertTrue(requirements.requireDaylightCycleOff());
        assertTrue(requirements.requireClearWeather());
        assertTrue(requirements.requireVsyncOff());
        assertEquals(260, requirements.minimumFrameLimit());
        assertTrue(requirements.requireFocused());
        assertTrue(requirements.requireSpectator());
        assertTrue(requirements.requireShadersDisabled());
        assertTrue(requirements.requireDistantHorizonsDisabled());
        assertEquals(40, requirements.focusGraceTicks());
        assertEquals(2400, requirements.maximumStallTicks());
    }

    @Test
    void requirementsClampOutOfRangeValuesAndNormalizeTime() {
        EditionBenchmarkGuard.Requirements clampedLow = new EditionBenchmarkGuard.Requirements(
                null, -5, -10, -3,
                false, false, false, -100, false, false,
                false, false, -1, 10
        );
        assertEquals("", clampedLow.expectedDimension());
        assertEquals(0, clampedLow.expectedRenderDistance());
        assertEquals(-1, clampedLow.expectedTimeOfDay());
        assertEquals(0, clampedLow.timeTolerance());
        assertEquals(0, clampedLow.minimumFrameLimit());
        assertEquals(0, clampedLow.focusGraceTicks());
        assertEquals(200, clampedLow.maximumStallTicks());

        EditionBenchmarkGuard.Requirements clampedHigh = new EditionBenchmarkGuard.Requirements(
                "  minecraft:the_nether  ", 256, 25000, 9999,
                true, true, true, 5000, true, true,
                true, true, 999, 999999
        );
        assertEquals("minecraft:the_nether", clampedHigh.expectedDimension());
        assertEquals(64, clampedHigh.expectedRenderDistance());
        assertEquals(1000, clampedHigh.expectedTimeOfDay());
        assertEquals(1200, clampedHigh.timeTolerance());
        assertEquals(1000, clampedHigh.minimumFrameLimit());
        assertEquals(200, clampedHigh.focusGraceTicks());
        assertEquals(72000, clampedHigh.maximumStallTicks());
    }

    @Test
    void withRenderDistanceOverridesOnlyRenderDistance() {
        EditionBenchmarkGuard.Requirements base = EditionBenchmarkGuard.Requirements.deterministic();
        EditionBenchmarkGuard.Requirements updated = base.withRenderDistance(16);

        assertEquals(16, updated.expectedRenderDistance());
        assertEquals(base.expectedDimension(), updated.expectedDimension());
        assertEquals(base.expectedTimeOfDay(), updated.expectedTimeOfDay());
        assertEquals(base.maximumStallTicks(), updated.maximumStallTicks());
    }

    @Test
    void circularDistanceWrapsAcrossMidnight() {
        assertEquals(0L, EditionBenchmarkGuard.circularDistance(6000L, 6000L));
        assertEquals(20L, EditionBenchmarkGuard.circularDistance(6020L, 6000L));
        assertEquals(20L, EditionBenchmarkGuard.circularDistance(23990L, 10L));
        assertEquals(20L, EditionBenchmarkGuard.circularDistance(10L, 23990L));
        assertEquals(12000L, EditionBenchmarkGuard.circularDistance(0L, 12000L));
        assertEquals(25L, EditionBenchmarkGuard.circularDistance(-10L, 15L));
    }

    @Test
    void inspectReportsNotReadyWhenMinecraftIsNull() {
        EditionBenchmarkGuard.Report report = EditionBenchmarkGuard.inspect(
                null, null, EditionBenchmarkGuard.Requirements.deterministic());

        assertFalse(report.valid());
        assertEquals(List.of("player/world is not ready"), report.failures());
        Map<String, Object> data = report.data();
        assertEquals(false, data.get("worldReady"));
        assertEquals(false, data.get("valid"));
    }

    @Test
    void reportPreservesInsertionOrder() {
        Map<String, Object> ordered = new java.util.LinkedHashMap<>();
        ordered.put("first", 1);
        ordered.put("second", 2);
        ordered.put("third", 3);
        EditionBenchmarkGuard.Report report = new EditionBenchmarkGuard.Report(true, List.of(), ordered);

        assertEquals(List.of("first", "second", "third"), List.copyOf(report.values().keySet()));
        assertEquals(List.of("first", "second", "third", "valid", "failures"),
                List.copyOf(report.data().keySet()));
    }
}
