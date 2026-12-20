package com.hoyin1600p.cma.edition.screens;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ScreenLogicTest {
    @Test void creationDefaultsAndConditionalStructures() {
        var defaults = WorldCreationOptions.parse("  Example  ", null, null, null, null, null);
        assertEquals("Example", defaults.name());
        assertEquals("creative", defaults.gameMode());
        assertEquals("flat", defaults.worldType());
        assertTrue(defaults.cheats());
        assertFalse(defaults.generateStructures());
        for (String type : WorldCreationOptions.WORLD_TYPES) {
            var options = WorldCreationOptions.parse("World", "survival", false, type, " 123 ", null);
            assertEquals(!List.of("flat", "debug").contains(type), options.generateStructures());
            assertEquals("123", options.seed());
            assertFalse(options.cheats());
            assertTrue(WorldCreationOptions.parse("World", "creative", true, type, "", true).generateStructures());
        }
    }

    @Test void rejectsInvalidCreationArguments() {
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse(" ", null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse("x".repeat(129), null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse("World", "adventure", null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse("World", "spectator", null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> WorldCreationOptions.parse("World", null, null, "unknown", null, null));
    }

    @Test void hardcoreUsesVanillasNoCheatsPolicy() {
        for (Boolean cheats : new Boolean[]{null, false, true}) {
            var options = WorldCreationOptions.parse("World", " HARDCORE ", cheats, "default", "123", true);
            assertEquals("hardcore", options.gameMode());
            assertFalse(options.cheats());
            assertTrue(options.generateStructures());
        }
    }

    @Test void privateAddressAdmissionNeverAcceptsPublicNamesOrAddresses() {
        for (String host : List.of("localhost", "127.1.2.3", "10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.0.1", "[::1]", "[fc00::1]", "[fd12::1]")) {
            assertEquals(25565, PrivateServerAddress.parse(host).port());
        }
        assertEquals(25566, PrivateServerAddress.parse("localhost:25566").port());
        assertEquals("::1", PrivateServerAddress.parse("[::1]:25566").host());
        for (String host : List.of("", "example.com", "8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.0.1", "169.254.169.254", "[fe80::1]", "[fec0::1]", "[2001:4860::1]", "[2002::1]", "[::ffff:8.8.8.8]", "localhost:65536", "localhost:-1")) {
            assertThrows(IllegalArgumentException.class, () -> PrivateServerAddress.parse(host));
        }
    }

    @Test void exactSelectionRejectsAmbiguityAndInvalidIndices() {
        List<String> entries = List.of("World", "world", "Other");
        assertEquals("Other", ExactSelection.select(entries, null, entry -> entry.equalsIgnoreCase("other"), false));
        assertEquals("world", ExactSelection.select(entries, 1, entry -> false, false));
        assertThrows(IllegalArgumentException.class, () -> ExactSelection.select(entries, null, entry -> entry.equalsIgnoreCase("WORLD"), false));
        assertThrows(IllegalArgumentException.class, () -> ExactSelection.select(entries, 3, entry -> true, false));
        assertThrows(IllegalArgumentException.class, () -> ExactSelection.select(entries, null, entry -> false, true));
        assertEquals("Only", ExactSelection.select(List.of("Only"), null, entry -> false, true));
    }

    @Test void epochsAdvanceOnScreenOverlayAndDimensions() {
        ScreenEpochTracker tracker = new ScreenEpochTracker();
        Object screen = new Object(), overlay = new Object();
        long first = tracker.observe(screen, null, 960, 540);
        assertEquals(first, tracker.observe(screen, null, 960, 540));
        long resized = tracker.observe(screen, null, 1280, 720);
        assertTrue(resized > first);
        assertThrows(IllegalStateException.class, () -> ScreenEpochTracker.requireCurrent(first, resized));
        long covered = tracker.observe(screen, overlay, 1280, 720);
        assertTrue(covered > resized);
        assertTrue(tracker.observe(new Object(), overlay, 1280, 720) > covered);
    }

    @Test void modifierMasksIncludeSuperAndRestoreAfterExceptions() {
        assertNull(ScreenModifiers.keyDown(340));
        for (int mask = 0; mask <= 15; mask++) {
            final int expected = mask;
            ScreenModifiers.with(mask, () -> {
                assertEquals((expected & 1) != 0, ScreenModifiers.keyDown(344));
                assertEquals((expected & 2) != 0, ScreenModifiers.keyDown(341));
                assertEquals((expected & 4) != 0, ScreenModifiers.keyDown(346));
                assertEquals((expected & 8) != 0, ScreenModifiers.keyDown(343));
                assertNull(ScreenModifiers.keyDown(65));
                return null;
            });
        }
        ScreenModifiers.with(1, () -> {
            assertThrows(IllegalStateException.class, () -> ScreenModifiers.with(8, () -> { throw new IllegalStateException("test"); }));
            assertEquals(Boolean.TRUE, ScreenModifiers.keyDown(340));
            assertEquals(Boolean.FALSE, ScreenModifiers.keyDown(343));
            return null;
        });
        assertNull(ScreenModifiers.keyDown(340));
    }

    @Test void textReplacementCoordinatesArePairedAndSecretsAreRedacted() {
        assertThrows(IllegalArgumentException.class, () -> new TextReplacementOptions("text", 1, 5, null));
        assertThrows(IllegalArgumentException.class, () -> new TextReplacementOptions("text", 1, null, 5));
        assertThrows(IllegalArgumentException.class, () -> new TextReplacementOptions("text", 1, -1, 5));
        assertThrows(IllegalArgumentException.class, () -> new TextReplacementOptions("text", -1, null, null));
        assertThrows(IllegalArgumentException.class, () -> new TextReplacementOptions("x".repeat(4097), 1, null, null));
        assertFalse(TextFieldPrivacy.redact(false, false, "World name"));
        assertTrue(TextFieldPrivacy.redact(false, false, "API key"));
        assertTrue(TextFieldPrivacy.redact(false, true, "Field"));
        assertTrue(TextFieldPrivacy.redact(true, false, "Field"));
    }
}
