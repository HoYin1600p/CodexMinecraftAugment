package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeTeleportTest {
    @Test
    void autoFliesWhereFlightIsAllowedAndSlowFallsElsewhere() {
        assertEquals(SafeTeleport.FLY, SafeTeleport.chooseSafety("auto", true));
        assertEquals(SafeTeleport.SLOW_FALLING, SafeTeleport.chooseSafety("auto", false));
        assertEquals(SafeTeleport.NONE, SafeTeleport.chooseSafety("none", false));
        assertThrows(IllegalArgumentException.class, () -> SafeTeleport.chooseSafety("fly", false));
        assertThrows(IllegalArgumentException.class, () -> SafeTeleport.chooseSafety("jump", true));
    }

    @Test
    void aSafeLandingHasNoWarnings() {
        assertTrue(SafeTeleport.warnings(SafeTeleport.SLOW_FALLING, false, true, 0, 0.0, 0.0).isEmpty());
        assertTrue(SafeTeleport.warnings(SafeTeleport.FLY, false, true, 5, 0.0, 0.0).isEmpty());
    }

    @Test
    void theVoidADropAFallAndDamageAreNamed() {
        List<String> warnings = SafeTeleport.warnings(SafeTeleport.SLOW_FALLING, true, false, 40, 6.0, 3.0);

        assertEquals(4, warnings.size());
        assertTrue(warnings.get(0).contains("void"));
        assertTrue(warnings.get(1).contains("40 open blocks"));
        assertTrue(warnings.get(2).contains("fell 6.0"));
        assertTrue(warnings.get(3).contains("3.0 damage"));
    }

    @Test
    void theTeleportRunsInTheTargetDimensionWhenOneIsGiven() {
        assertEquals("/tp @s 1.000000 2.000000 3.000000 90.000 0.000",
                SafeTeleport.teleportCommand("", 1, 2, 3, 90, 0));
        assertEquals("/execute in the_vault:vault_1 run tp @s 1.000000 2.000000 3.000000 90.000 0.000",
                SafeTeleport.teleportCommand("the_vault:vault_1", 1, 2, 3, 90, 0));
    }
}
