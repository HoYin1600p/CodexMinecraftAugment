package com.hoyin1600p.cma.edition.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditionSettingsTest {
    @Test
    void emptyFileUsesSafeDefaults() {
        EditionSettings settings = EditionSettings.parse("", "test");

        assertFalse(settings.bridgeEnabled());
        assertFalse(settings.autoArmOnStart());
        assertFalse(settings.bridge().allowMultiplayerControl());
        assertFalse(settings.bridge().suppressMouseGrab());
        assertEquals(47653, settings.bridge().port());
        assertTrue(settings.auditLogEnabled());
        assertEquals(144000, settings.maxActionTicks());
    }

    @Test
    void readsForgeEditionFileAndIgnoresUnknownSections() {
        String forgeFile = String.join("\n",
                "[control]",
                "\tauditLogEnabled = false",
                "\tresultHistoryLimit = 64",
                "\tdefenseEnabled = true",
                "[bridge]",
                "\t# comment with = sign",
                "\tenabled = true",
                "\tautoArmOnStart = true",
                "\tsuppressMouseGrab = true",
                "\tport = 47700",
                "[spark]",
                "\tstartCommand = \"sparkc profiler start --thread *\"",
                "[observations]",
                "\tjpegQuality = 0.84");

        EditionSettings settings = EditionSettings.parse(forgeFile, "test");

        assertTrue(settings.bridgeEnabled());
        assertTrue(settings.autoArmOnStart());
        assertTrue(settings.bridge().suppressMouseGrab());
        assertEquals(47700, settings.bridge().port());
        assertFalse(settings.auditLogEnabled());
        assertEquals(64, settings.resultHistoryLimit());
    }

    @Test
    void rejectsOutOfRangePort() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> EditionSettings.parse("[bridge]\nport = 80", "test"));
        assertTrue(failure.getMessage().contains("bridge.port"));
    }

    @Test
    void rejectsNonBooleanFlag() {
        assertThrows(IllegalArgumentException.class, () -> EditionSettings.parse("[bridge]\nenabled = yes", "test"));
    }

    @Test
    void rejectsMalformedLine() {
        assertThrows(IllegalArgumentException.class, () -> EditionSettings.parse("[bridge]\nenabled", "test"));
    }
}
