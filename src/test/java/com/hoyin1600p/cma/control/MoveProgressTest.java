package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MoveProgressTest {
    private static final String OVERWORLD = "minecraft:overworld";

    @Test
    void aPortalCrossingStopsTheMove() {
        MoveProgress progress = new MoveProgress(10, 0.2);

        assertNull(progress.check(true, false, OVERWORLD, OVERWORLD, 9.8));
        assertEquals("dimension_changed", progress.check(true, false, OVERWORLD, "the_vault:vault_1", 30).reason());
    }

    @Test
    void aPlayerWhoStopsGettingCloserStallsInsteadOfSteeringForever() {
        MoveProgress progress = new MoveProgress(10, 0.2);
        MoveProgress.Stop stop = null;
        for (int tick = 0; tick <= MoveProgress.STALL_TICKS && stop == null; tick++) {
            stop = progress.check(true, false, OVERWORLD, OVERWORLD, 6.0);
        }
        assertEquals("stalled", stop.reason());
    }

    @Test
    void deathAndLeavingTheWorldStopTheMove() {
        assertEquals("died", new MoveProgress(5, 0.2).check(true, true, OVERWORLD, OVERWORLD, 5).reason());
        assertEquals("left_world", new MoveProgress(5, 0.2).check(false, false, OVERWORLD, "", Double.NaN).reason());
    }

    @Test
    void aSteadyMoveRunsUntilItsTimeBudget() {
        MoveProgress progress = new MoveProgress(2, 0.2);
        double remaining = 2;
        MoveProgress.Stop stop = null;
        int ticks = 0;
        while (stop == null) {
            remaining = Math.max(0.0, remaining - 0.06);
            stop = remaining > 0 ? progress.check(true, false, OVERWORLD, OVERWORLD, remaining) : null;
            ticks++;
            if (remaining == 0) {
                break;
            }
        }
        assertNull(stop);
        assertEquals(34, ticks);
    }
}
