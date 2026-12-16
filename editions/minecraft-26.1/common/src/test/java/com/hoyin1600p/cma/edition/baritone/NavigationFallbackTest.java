package com.hoyin1600p.cma.edition.baritone;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NavigationFallbackTest {
    @Test
    void validatesConstructorArguments() {
        assertThrows(IllegalArgumentException.class, () -> new NavigationFallback(-1, 2, 100));
        assertThrows(IllegalArgumentException.class, () -> new NavigationFallback(3, 2, 100));
        assertThrows(IllegalArgumentException.class, () -> new NavigationFallback(0, 129, 100));
        assertThrows(IllegalArgumentException.class, () -> new NavigationFallback(0, 2, 0));
    }

    @Test
    void arrivesWithoutFallback() {
        NavigationFallback fallback = new NavigationFallback(1, 3, 20);

        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, true, false, true));
        assertEquals(NavigationFallback.Decision.ARRIVED, fallback.tick(true, true, false, true));
        assertEquals(1, fallback.activeRadius());
        assertEquals(1, fallback.requestedRadius());
        assertEquals(2, fallback.elapsedTicks());
        assertFalse(fallback.fallbackUsed());
    }

    @Test
    void expandsFallbackRadiusAfterGraceTicksThenReportsUnreachable() {
        NavigationFallback fallback = new NavigationFallback(0, 2, 50);

        // First two ticks never trigger idle fallback even when Baritone is not active yet.
        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, false, false, false));
        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, false, false, false));
        assertEquals(0, fallback.activeRadius());

        // Tick 3 expands radius from 0 to 1.
        assertEquals(NavigationFallback.Decision.EXPAND_RADIUS, fallback.tick(false, false, false, false));
        assertEquals(1, fallback.activeRadius());
        assertTrue(fallback.fallbackUsed());

        // Calculating or active path keeps waiting without expanding.
        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, false, true, false));
        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, false, false, true));
        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, true, false, false));
        assertEquals(1, fallback.activeRadius());

        // Next idle tick expands radius from 1 to 2.
        assertEquals(NavigationFallback.Decision.EXPAND_RADIUS, fallback.tick(false, false, false, false));
        assertEquals(2, fallback.activeRadius());

        // Reaching the fallback goal succeeds with fallbackUsed=true.
        NavigationFallback arriveFallback = new NavigationFallback(0, 2, 50);
        arriveFallback.tick(false, false, false, false);
        arriveFallback.tick(false, false, false, false);
        assertEquals(NavigationFallback.Decision.EXPAND_RADIUS, arriveFallback.tick(false, false, false, false));
        assertEquals(NavigationFallback.Decision.ARRIVED, arriveFallback.tick(true, true, false, true));
        assertTrue(arriveFallback.fallbackUsed());
        assertEquals(1, arriveFallback.activeRadius());

        // Once at maximumFallbackRadius, idle reports UNREACHABLE.
        assertEquals(NavigationFallback.Decision.UNREACHABLE, fallback.tick(false, false, false, false));
    }

    @Test
    void timesOutStrictlyAfterTimeoutTicks() {
        NavigationFallback fallback = new NavigationFallback(0, 2, 3);

        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, true, false, true));
        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, true, false, true));
        assertEquals(NavigationFallback.Decision.CONTINUE, fallback.tick(false, true, false, true));
        assertEquals(NavigationFallback.Decision.TIMED_OUT, fallback.tick(true, true, false, true));
        assertEquals(4, fallback.elapsedTicks());
    }
}
