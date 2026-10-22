package com.hoyin1600p.cma.screen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldCreationOptionsTest {
    @Test
    void appliesDocumentedDefaults() {
        WorldCreationOptions options = WorldCreationOptions.parse("  Test World ", null, null, null, null, null);
        assertEquals("Test World", options.name());
        assertEquals("creative", options.gameMode());
        assertTrue(options.cheats());
        assertEquals("flat", options.worldType());
        assertEquals("", options.seed());
        assertFalse(options.generateStructures());
    }

    @Test
    void structuresDefaultOnForGeneratedTerrainAndExplicitValueWins() {
        assertTrue(WorldCreationOptions.parse("a", "survival", false, "default", "123", null).generateStructures());
        assertTrue(WorldCreationOptions.parse("a", null, null, "amplified", null, null).generateStructures());
        assertFalse(WorldCreationOptions.parse("a", null, null, "debug", null, null).generateStructures());
        assertTrue(WorldCreationOptions.parse("a", null, null, "flat", null, true).generateStructures());
        assertFalse(WorldCreationOptions.parse("a", null, null, "default", null, false).generateStructures());
    }

    @Test
    void normalizesCaseAndKeepsCheatsOff() {
        WorldCreationOptions options = WorldCreationOptions.parse("a", " Spectator ", false, "LARGE_BIOMES", " seed ", null);
        assertEquals("spectator", options.gameMode());
        assertFalse(options.cheats());
        assertEquals("large_biomes", options.worldType());
        assertEquals("seed", options.seed());
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse(" ", null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse("a", "hardcore", null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse("a", null, null, "superflat", null, null));
        assertThrows(IllegalArgumentException.class,
                () -> WorldCreationOptions.parse("x".repeat(129), null, null, null, null, null));
    }
}
