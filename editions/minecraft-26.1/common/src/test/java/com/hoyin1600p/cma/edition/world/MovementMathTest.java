package com.hoyin1600p.cma.edition.world;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MovementMathTest {
    @Test
    void minecraftCardinalYawsProducePositiveForwardProgress() {
        String[] directions = {"north", "east", "south", "west"};
        double[] dx = {0, 10, 0, -10};
        double[] dz = {-10, 0, 10, 0};
        for (int i = 0; i < directions.length; i++) {
            var progress = MovementMath.progress(dx[i], dz[i], MovementMath.cardinalYaw(directions[i]));
            assertEquals(10, progress.forward(), 1.0e-10);
            assertEquals(10, progress.traveled(), 1.0e-10);
            assertEquals(0, progress.lateral(), 1.0e-10);
        }
        assertThrows(IllegalArgumentException.class, () -> MovementMath.cardinalYaw("up"));
    }

    @Test
    void detectsLateralDriftAndBackwardMotionInsteadOfCountingOnlyDistance() {
        var sideways = MovementMath.progress(3, 4, 0);
        assertEquals(4, sideways.forward(), 1.0e-10);
        assertEquals(5, sideways.traveled(), 1.0e-10);
        assertEquals(3, sideways.lateral(), 1.0e-10);
        assertEquals(-4, MovementMath.progress(0, -4, 0).forward(), 1.0e-10);
        var diagonal = MovementMath.progress(-5, 5, 45);
        assertEquals(Math.sqrt(50), diagonal.forward(), 1.0e-10);
        assertEquals(0, diagonal.lateral(), 1.0e-10);
    }
}
