package com.hoyin1600p.cma.edition.config;

import com.hoyin1600p.cma.baritone.BaritonePolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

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
        assertEquals(BaritonePolicy.defaults(), settings.baritone());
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

    @Test
    void parsesBaritoneSectionAndRejectsOutOfRangeTimeout() {
        String toml = String.join("\n",
                "[baritone]",
                "\tenabled = false",
                "\tallowBreak = true",
                "\tallowPlace = false",
                "\tallowInventory = true",
                "\tallowWaterBucketFall = false",
                "\tallowPortals = true",
                "\tchatCommands = false",
                "\trenderPath = true",
                "\trenderGoal = true",
                "\tnavigationTimeoutTicks = 600");

        EditionSettings settings = EditionSettings.parse(toml, "test");
        BaritonePolicy baritone = settings.baritone();

        assertFalse(baritone.enabled());
        assertTrue(baritone.allowBreak());
        assertFalse(baritone.allowPlace());
        assertTrue(baritone.allowInventory());
        assertFalse(baritone.allowWaterBucketFall());
        assertTrue(baritone.allowPortals());
        assertFalse(baritone.chatCommands());
        assertTrue(baritone.renderPath());
        assertTrue(baritone.renderGoal());
        assertEquals(600, baritone.navigationTimeoutTicks());

        IllegalArgumentException tooLow = assertThrows(IllegalArgumentException.class,
                () -> EditionSettings.parse("[baritone]\nnavigationTimeoutTicks = 19", "test"));
        assertTrue(tooLow.getMessage().contains("baritone.navigationTimeoutTicks"));

        IllegalArgumentException tooHigh = assertThrows(IllegalArgumentException.class,
                () -> EditionSettings.parse("[baritone]\nnavigationTimeoutTicks = 144001", "test"));
        assertTrue(tooHigh.getMessage().contains("baritone.navigationTimeoutTicks"));
    }

    @Test
    void defaultFileRoundTripAndReloadBaritonePolicy(@TempDir Path configDir) throws Exception {
        assertEquals(BaritonePolicy.defaults(), EditionSettings.reloadBaritonePolicy(configDir));

        EditionSettings created = EditionSettings.loadOrCreate(configDir);
        assertEquals(BaritonePolicy.defaults(), created.baritone());

        Path configFile = configDir.resolve(EditionSettings.FILE_NAME);
        String text = Files.readString(configFile, StandardCharsets.UTF_8);
        assertTrue(text.contains("[baritone]"));
        assertTrue(text.contains("navigationTimeoutTicks = 12000"));

        Files.writeString(configFile, "[baritone]\nenabled = false\nnavigationTimeoutTicks = 2400\n",
                StandardCharsets.UTF_8);
        BaritonePolicy reloaded = EditionSettings.reloadBaritonePolicy(configDir);
        assertFalse(reloaded.enabled());
        assertEquals(2400, reloaded.navigationTimeoutTicks());
    }
}
