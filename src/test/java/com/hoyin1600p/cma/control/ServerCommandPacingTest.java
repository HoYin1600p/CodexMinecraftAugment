package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerCommandPacingTest {
    @AfterEach
    void reset() {
        ServerCommandPacing.resetForTests();
    }

    @Test
    void theFirstCommandIsNeverHeldBack() {
        ServerCommandPacing.resetForTests();
        assertTrue(ServerCommandPacing.ready(42L));
    }

    @Test
    void aCommandInTheSameTickOrTheNextWaitsForTheSpacing() {
        long sent = 5_000_000_000L;
        ServerCommandPacing.recordSent(sent);
        assertFalse(ServerCommandPacing.ready(sent));
        assertFalse(ServerCommandPacing.ready(sent + 50_000_000L));
        assertTrue(ServerCommandPacing.ready(sent + ServerCommandPacing.MIN_SPACING_NANOS));
    }

    @Test
    void theSpacingStaysAboveVelocitysDefaultCommandRateLimit() {
        long velocityDefaultNanos = 50_000_000L;
        assertTrue(ServerCommandPacing.MIN_SPACING_NANOS > velocityDefaultNanos);
        assertFalse(ServerCommandPacing.spacingElapsed(0L, velocityDefaultNanos));
    }
}
