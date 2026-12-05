package com.hoyin1600p.cma.vault;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VaultMathTest {
    @Test
    void regionsUseFloorDivisionForNegativeCoordinates() {
        assertEquals(0, VaultMath.regionOf(0, 47));
        assertEquals(0, VaultMath.regionOf(46, 47));
        assertEquals(1, VaultMath.regionOf(47, 47));
        assertEquals(-1, VaultMath.regionOf(-1, 47));
        assertEquals(-1, VaultMath.regionOf(-47, 47));
        assertEquals(-2, VaultMath.regionOf(-48, 47));
        assertThrows(IllegalArgumentException.class, () -> VaultMath.regionOf(5, 0));
    }

    @Test
    void boundsCoverExactlyOneCellIncludingNegativeRegions() {
        VaultMath.Bounds origin = VaultMath.bounds(0, 0, 47, 47);
        assertEquals(new VaultMath.Bounds(0, 0, 46, 46), origin);
        VaultMath.Bounds negative = VaultMath.bounds(-1, -2, 47, 31);
        assertEquals(-47, negative.minX());
        assertEquals(-1, negative.maxX());
        assertEquals(-62, negative.minZ());
        assertEquals(-32, negative.maxZ());
        for (int block = -200; block <= 200; block++) {
            int region = VaultMath.regionOf(block, 47);
            assertTrue(VaultMath.bounds(region, 0, 47, 47).contains(block, 0), "block " + block);
        }
        assertEquals(23, VaultMath.centre(0, 47));
        assertEquals(-24, VaultMath.centre(-1, 47));
    }

    @Test
    void timeLeftFollowsTimerAndStopwatchFormulas() {
        assertEquals(1200, VaultMath.timeLeft(VaultMath.ClockKind.TIMER, 1200, 50, null));
        assertEquals(700, VaultMath.timeLeft(VaultMath.ClockKind.STOPWATCH, 999, 300, 1000));
        assertNull(VaultMath.timeLeft(VaultMath.ClockKind.STOPWATCH, 999, 300, null));
        assertNull(VaultMath.timeLeft(VaultMath.ClockKind.OTHER, 999, 300, 1000));
    }

    @Test
    void timerEditsWriteDisplayTimeAndNeverGoBelowZero() {
        VaultMath.TimeEdit add = VaultMath.planTimeEdit(VaultMath.ClockKind.TIMER, 1200, 10, null, true, 30);
        assertEquals("display_time", add.field());
        assertEquals(1800, add.newValue());
        assertEquals(1200, add.oldTimeLeftTicks());
        assertEquals(1800, add.newTimeLeftTicks());
        assertFalse(add.clamped());

        VaultMath.TimeEdit subtract = VaultMath.planTimeEdit(VaultMath.ClockKind.TIMER, 100, 10, null, true, -60);
        assertEquals(0, subtract.newValue());
        assertTrue(subtract.clamped());

        VaultMath.TimeEdit set = VaultMath.planTimeEdit(VaultMath.ClockKind.TIMER, 100, 10, null, false, 90);
        assertEquals(1800, set.newValue());
    }

    @Test
    void stopwatchEditsMoveTheLimitSoTimeLeftChanges() {
        VaultMath.TimeEdit add = VaultMath.planTimeEdit(VaultMath.ClockKind.STOPWATCH, 5000, 400, 1000, true, 10);
        assertEquals("limit", add.field());
        assertEquals(1000, add.oldValue());
        assertEquals(1200, add.newValue());
        assertEquals(600, add.oldTimeLeftTicks());
        assertEquals(800, add.newTimeLeftTicks());

        VaultMath.TimeEdit set = VaultMath.planTimeEdit(VaultMath.ClockKind.STOPWATCH, 5000, 400, 1000, false, 5);
        assertEquals(500, set.newValue());
        assertEquals(100, set.newTimeLeftTicks());
    }

    @Test
    void timeEditsRejectInvalidInput() {
        assertThrows(IllegalArgumentException.class,
                () -> VaultMath.planTimeEdit(VaultMath.ClockKind.TIMER, 1, 1, null, true, 86_401));
        assertThrows(IllegalArgumentException.class,
                () -> VaultMath.planTimeEdit(VaultMath.ClockKind.TIMER, 1, 1, null, false, -1));
        assertThrows(IllegalStateException.class,
                () -> VaultMath.planTimeEdit(VaultMath.ClockKind.OTHER, 1, 1, null, true, 5));
        assertThrows(IllegalStateException.class,
                () -> VaultMath.planTimeEdit(VaultMath.ClockKind.STOPWATCH, 1, 1, null, true, 5));
    }

    @Test
    void cakeStateDistinguishesReadyGeneratingCompleteAndNone() {
        assertEquals("none", VaultMath.cakeState(false, false, false, null, null));
        assertEquals("ready", VaultMath.cakeState(true, true, false, 2, 10));
        assertEquals("generating", VaultMath.cakeState(true, false, true, 3, 10));
        assertEquals("complete", VaultMath.cakeState(true, false, false, 10, 10));
        assertEquals("ready", VaultMath.cakeState(true, true, false, 25, null));
        assertEquals("none", VaultMath.cakeState(true, false, false, 3, 10));
    }

    @Test
    void completionRulesFollowTheObjectiveGateTable() {
        assertEquals(VaultMath.CompletionRule.COUNT_TO_TARGET,
                VaultMath.completionRule("the_vault:cake", Set.of("COUNT", "TARGET", "CAKE_POS"), true));
        assertEquals(VaultMath.CompletionRule.INFINITE_CAKE,
                VaultMath.completionRule("the_vault:cake", Set.of("COUNT", "TARGET", "CAKE_POS"), false));
        assertEquals(VaultMath.CompletionRule.COUNT_TO_TARGET,
                VaultMath.completionRule("the_vault:monolith", Set.of("COUNT", "TARGET", "BASE_TARGET"), true));
        assertEquals(VaultMath.CompletionRule.COMPLETED_PLAYERS,
                VaultMath.completionRule("the_vault:lodestone", Set.of("COMPLETED_PLAYERS"), false));
        assertEquals(VaultMath.CompletionRule.BOSS_DEAD,
                VaultMath.completionRule("the_vault:kill_boss", Set.of("BOSS_DEAD"), false));
        assertEquals(VaultMath.CompletionRule.GOALS,
                VaultMath.completionRule("the_vault:scavenger", Set.of("GOALS"), false));
        assertEquals(VaultMath.CompletionRule.UNSUPPORTED,
                VaultMath.completionRule("the_vault:obelisk", Set.of(), false));
        assertEquals(VaultMath.CompletionRule.UNSUPPORTED,
                VaultMath.completionRule("the_vault:bingo", Set.of("GOALS"), false));
        assertEquals(VaultMath.CompletionRule.BINGO_BOARD,
                VaultMath.completionRule("the_vault:bingo", Set.of("TASK"), false));
        assertEquals(VaultMath.CompletionRule.TILES,
                VaultMath.completionRule("the_vault:scavenger_bingo", Set.of("TILES"), false));
        assertEquals(VaultMath.CompletionRule.UNSUPPORTED,
                VaultMath.completionRule("examplevault:scaling_scavenger_bingo", Set.of("TILES"), false),
                "only Vault Hunters' own boards");
    }

    @Test
    void portalFrameSurroundsThePlayerWithTheBottomBarUnderTheirFeet() {
        VaultMath.PortalFrame north = VaultMath.portalFrame(10, 64, -5, 180.0F);
        assertEquals("x", north.axis());
        assertEquals(new VaultMath.Cell(10, 63, -5), north.below());
        assertEquals(14, north.frame().size());
        assertEquals(VaultMath.PORTAL_OPENING_WIDTH * VaultMath.PORTAL_OPENING_HEIGHT, north.opening().size());
        assertTrue(north.opening().contains(north.feet()));
        assertTrue(north.opening().contains(new VaultMath.Cell(11, 64, -5)), "facing north the opening extends east");
        assertTrue(north.opening().contains(new VaultMath.Cell(10, 66, -5)));
        assertTrue(north.frame().contains(north.below()));
        assertTrue(north.frame().contains(new VaultMath.Cell(9, 67, -5)));
        assertTrue(north.frame().contains(new VaultMath.Cell(12, 63, -5)));
        assertTrue(north.frame().stream().allMatch(cell -> cell.z() == -5));

        VaultMath.PortalFrame east = VaultMath.portalFrame(0, 70, 0, -90.0F);
        assertEquals("z", east.axis());
        assertTrue(east.opening().contains(new VaultMath.Cell(0, 70, 1)), "facing east the opening extends south");
        assertTrue(east.frame().stream().allMatch(cell -> cell.x() == 0));

        assertEquals(VaultMath.portalFrame(0, 70, 0, 0.0F), VaultMath.portalFrame(0, 70, 0, 359.0F), "yaw wraps around");
        assertTrue(VaultMath.portalFrame(0, 70, 0, 0.0F).opening().contains(new VaultMath.Cell(-1, 70, 0)),
                "facing south the opening extends west");
    }
}
