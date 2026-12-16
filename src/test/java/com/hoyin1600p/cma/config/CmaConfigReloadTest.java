package com.hoyin1600p.cma.config;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.core.io.WritingMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CmaConfigReloadTest {
    @Test
    void reloadIntoAutosaveFileConfigPreservesUnreloadedNonBaritoneDiskEditsAndRejectsInvalidConfig(
            @TempDir Path tempDir
    ) throws Exception {
        Path configFile = tempDir.resolve("cma-client.toml");
        Files.writeString(
                configFile,
                "[bridge]\nport = 47653\n\n[baritone]\nenabled = true\nrenderPath = false\nnavigationTimeoutTicks = 12000\n",
                StandardCharsets.UTF_8
        );
        try (CommentedFileConfig fileConfig = CommentedFileConfig.builder(configFile)
                .sync()
                .autosave()
                .preserveInsertionOrder()
                .writingMode(WritingMode.REPLACE)
                .build()) {
            fileConfig.load();
            CmaConfig.SPEC.setConfig(fileConfig);

            assertFalse(CmaConfig.reloadFromDisk(), "Unbound production reloadFromDisk() must return false");
            assertFalse(CmaConfig.reloadIntoFileConfig(tempDir.resolve("missing.toml"), fileConfig));
            assertTrue(CmaConfig.BARITONE_ENABLED.get());
            assertEquals(47653, CmaConfig.BRIDGE_PORT.get());

            // Edit BOTH a [baritone] key and a non-[baritone] key directly on disk without reloading fileConfig first.
            String updatedToml =
                    "[bridge]\nport = 48123\n\n[baritone]\nenabled = false\nrenderPath = true\nnavigationTimeoutTicks = 600\n";
            Files.writeString(configFile, updatedToml, StandardCharsets.UTF_8);

            assertTrue(CmaConfig.reloadIntoFileConfig(configFile, fileConfig));
            assertFalse(CmaConfig.BARITONE_ENABLED.get());
            assertTrue(CmaConfig.BARITONE_RENDER_PATH.get());
            assertEquals(600, CmaConfig.BARITONE_NAVIGATION_TIMEOUT_TICKS.get());
            assertEquals(48123, CmaConfig.BRIDGE_PORT.get());
            // Critical regression assertion: autosave config must NOT write stale state back over disk edits.
            String diskAfterReload = Files.readString(configFile, StandardCharsets.UTF_8);
            assertTrue(diskAfterReload.contains("port = 48123"), "Non-baritone disk edit was clobbered: " + diskAfterReload);
            assertTrue(diskAfterReload.contains("enabled = false"), "Baritone disk edit was clobbered: " + diskAfterReload);

            // Invalid baritone value must be rejected without mutating live fileConfig or policy.
            Files.writeString(
                    configFile,
                    "[bridge]\nport = 48123\n\n[baritone]\nenabled = \"not-a-boolean\"\n",
                    StandardCharsets.UTF_8
            );
            assertThrows(IllegalStateException.class, () -> CmaConfig.reloadIntoFileConfig(configFile, fileConfig));
            assertFalse(CmaConfig.BARITONE_ENABLED.get());
            assertEquals(Boolean.FALSE, fileConfig.get(List.of("baritone", "enabled")));

            // Malformed TOML must be rejected without mutating live fileConfig or policy.
            Files.writeString(configFile, "[baritone\nenabled = true\n", StandardCharsets.UTF_8);
            assertThrows(IllegalStateException.class, () -> CmaConfig.reloadIntoFileConfig(configFile, fileConfig));
            assertFalse(CmaConfig.BARITONE_ENABLED.get());
            assertEquals(Boolean.FALSE, fileConfig.get(List.of("baritone", "enabled")));

            // Missing file must not crash or fail open to default enabled=true.
            assertFalse(CmaConfig.reloadIntoFileConfig(tempDir.resolve("deleted.toml"), fileConfig));
            assertFalse(CmaConfig.BARITONE_ENABLED.get());

            // Restoring enabled = true takes effect immediately on the next reload.
            Files.writeString(
                    configFile,
                    "[bridge]\nport = 48123\n\n[baritone]\nenabled = true\nrenderPath = false\nnavigationTimeoutTicks = 12000\n",
                    StandardCharsets.UTF_8
            );
            assertTrue(CmaConfig.reloadIntoFileConfig(configFile, fileConfig));
            assertTrue(CmaConfig.BARITONE_ENABLED.get());
            assertFalse(CmaConfig.BARITONE_RENDER_PATH.get());
            assertEquals(12000, CmaConfig.BARITONE_NAVIGATION_TIMEOUT_TICKS.get());
        } finally {
            CmaConfig.SPEC.setConfig(null);
        }
    }
}
