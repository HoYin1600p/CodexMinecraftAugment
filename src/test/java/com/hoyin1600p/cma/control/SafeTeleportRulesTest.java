package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeTeleportRulesTest {
    @Test
    void autoFliesInCreativeOrSpectatorAndSlowFallsElsewhere() {
        assertEquals(SafeTeleportRules.FLY, SafeTeleportRules.chooseSafety("auto", true, true));
        assertEquals(SafeTeleportRules.SLOW_FALLING, SafeTeleportRules.chooseSafety("auto", false, false));
        assertEquals(SafeTeleportRules.NONE, SafeTeleportRules.chooseSafety("none", false, false));
        assertThrows(IllegalArgumentException.class, () -> SafeTeleportRules.chooseSafety("fly", false, false));
        assertThrows(IllegalArgumentException.class, () -> SafeTeleportRules.chooseSafety("jump", true, true));
    }

    // a survival player whose server lets them fly would stay flying after arrival: no step-up, not on the ground
    @Test
    void autoSlowFallsASurvivalPlayerWhoMayFly() {
        assertEquals(SafeTeleportRules.SLOW_FALLING, SafeTeleportRules.chooseSafety("auto", true, false));
        assertEquals(SafeTeleportRules.FLY, SafeTeleportRules.chooseSafety("fly", true, false));
    }

    // a LuckPerms deny on command.effect.give refuses Slow Falling while /tp still works (Skyvault staff group)
    @Test
    void onlyAutoTeleportsOnWhenTheServerRefusesSlowFalling() {
        assertTrue(SafeTeleportRules.continuesWithoutSlowFalling("auto"));
        assertTrue(SafeTeleportRules.continuesWithoutSlowFalling("AUTO"));
        assertTrue(SafeTeleportRules.continuesWithoutSlowFalling(null));
        assertFalse(SafeTeleportRules.continuesWithoutSlowFalling("slow_falling"));
        assertTrue(SafeTeleportRules.slowFallingRefusedWarning("Incorrect argument for command")
                .contains("Incorrect argument for command"));
    }

    @Test
    void aPlayerLeftFlyingOutsideCreativeOrSpectatorIsNamed() {
        List<String> warnings = SafeTeleportRules.warnings(SafeTeleportRules.FLY, true, false, true, 0, 0.0, 0.0);

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("left flying"));
    }

    @Test
    void onlyCreativeAndSpectatorFlyByThemselves() {
        assertTrue(SafeTeleportRules.isFlyingGameMode("creative"));
        assertTrue(SafeTeleportRules.isFlyingGameMode("spectator"));
        assertFalse(SafeTeleportRules.isFlyingGameMode("survival"));
        assertFalse(SafeTeleportRules.isFlyingGameMode("adventure"));
    }

    // a survival player still flying from an earlier safety=fly or their own toggle would arrive without step-up
    @Test
    void slowFallingEndsAFlightOutsideCreativeOrSpectatorOnly() {
        assertTrue(SafeTeleportRules.shouldEndFlight(SafeTeleportRules.SLOW_FALLING, false, true));
        assertFalse(SafeTeleportRules.shouldEndFlight(SafeTeleportRules.SLOW_FALLING, false, false));
        assertFalse(SafeTeleportRules.shouldEndFlight(SafeTeleportRules.SLOW_FALLING, true, true));
        assertFalse(SafeTeleportRules.shouldEndFlight(SafeTeleportRules.FLY, false, true));
        assertFalse(SafeTeleportRules.shouldEndFlight(SafeTeleportRules.NONE, false, true));
    }

    @Test
    void aSafeLandingHasNoWarnings() {
        assertTrue(SafeTeleportRules.warnings(SafeTeleportRules.SLOW_FALLING, false, false, true, 0, 0.0, 0.0).isEmpty());
        assertTrue(SafeTeleportRules.warnings(SafeTeleportRules.FLY, false, false, true, 5, 0.0, 0.0).isEmpty());
    }

    @Test
    void theVoidADropAFallAndDamageAreNamed() {
        List<String> warnings = SafeTeleportRules.warnings(SafeTeleportRules.SLOW_FALLING, false, true, false, 40, 6.0, 3.0);

        assertEquals(4, warnings.size());
        assertTrue(warnings.get(0).contains("void"));
        assertTrue(warnings.get(1).contains("40 open blocks"));
        assertTrue(warnings.get(2).contains("fell 6.0"));
        assertTrue(warnings.get(3).contains("3.0 damage"));
    }

    @Test
    void theTeleportRunsInTheTargetDimensionWhenOneIsGiven() {
        assertEquals("/tp @s 1.000000 2.000000 3.000000 90.000 0.000",
                SafeTeleportRules.teleportCommand("", 1, 2, 3, 90, 0));
        assertEquals("/execute in the_vault:vault_1 run tp @s 1.000000 2.000000 3.000000 90.000 0.000",
                SafeTeleportRules.teleportCommand("the_vault:vault_1", 1, 2, 3, 90, 0));
    }
}
