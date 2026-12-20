package com.hoyin1600p.cma.edition.bridge;

import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeRegistryPhaseTest {
    private static final class ExtendedMenuScreen extends TitleScreen {
        private ExtendedMenuScreen() {
            super();
        }
    }

    private static final class CustomProgressScreen extends ProgressScreen {
        private CustomProgressScreen() {
            super(false);
        }
    }

    private static final class CustomReceivingLevelScreen extends ReceivingLevelScreen {
        private CustomReceivingLevelScreen() {
            super();
        }
    }

    private static final class CustomConnectScreen extends Screen {
        private CustomConnectScreen() {
            super(null);
        }
    }

    private static final class CustomModScreen extends Screen {
        private CustomModScreen() {
            super(null);
        }
    }

    @Test
    void classifiesTitleAndLoadingSubclassesWithoutBootstrap() {
        assertEquals("in_world", RuntimeRegistry.classifyScreenClass(null));
        assertEquals("title_screen", RuntimeRegistry.classifyScreenClass(TitleScreen.class));
        assertEquals("title_screen", RuntimeRegistry.classifyScreenClass(ExtendedMenuScreen.class));
        assertEquals("world_loading", RuntimeRegistry.classifyScreenClass(ConnectScreen.class));
        assertEquals("world_loading", RuntimeRegistry.classifyScreenClass(CustomConnectScreen.class));
        assertEquals("world_loading", RuntimeRegistry.classifyScreenClass(ProgressScreen.class));
        assertEquals("world_loading", RuntimeRegistry.classifyScreenClass(CustomProgressScreen.class));
        assertEquals("world_loading", RuntimeRegistry.classifyScreenClass(LevelLoadingScreen.class));
        assertEquals("world_loading", RuntimeRegistry.classifyScreenClass(ReceivingLevelScreen.class));
        assertEquals("world_loading", RuntimeRegistry.classifyScreenClass(CustomReceivingLevelScreen.class));
        assertEquals("screen:CustomModScreen", RuntimeRegistry.classifyScreenClass(CustomModScreen.class));
    }

    @Test
    void closeIsIdempotentAndTickAfterCloseDoesNotThrow(@TempDir Path tempDir) throws IOException {
        RuntimeRegistry registry = new RuntimeRegistry("1.18.2-test", tempDir, tempDir);
        assertFalse(registry.isClosed());
        assertEquals("starting", registry.lastPhase());

        registry.closeWithSnapshot(() -> Map.of("lifecyclePhase", "stopped", "processActive", false));
        assertTrue(registry.isClosed());
        assertEquals("stopped", registry.lastPhase());

        Path registryFile = tempDir.resolve("runtime").resolve("bridge-instance.json");
        assertTrue(Files.exists(registryFile));
        byte[] stoppedBytes = Files.readAllBytes(registryFile);
        String written = Files.readString(registryFile);
        assertTrue(written.contains("\"lifecyclePhase\": \"stopped\""));
        assertTrue(written.contains("\"processActive\": false"));

        AtomicInteger snapshotCalls = new AtomicInteger();
        registry.closeWithSnapshot(() -> {
            snapshotCalls.incrementAndGet();
            return Map.of();
        });
        assertEquals(0, snapshotCalls.get());
        assertDoesNotThrow(() -> registry.close(null, null, Map.of()));
        assertDoesNotThrow(() -> registry.tick(null, null, Map::of));
        assertDoesNotThrow(() -> registry.submitWrite("{}"));
        assertArrayEquals(stoppedBytes, Files.readAllBytes(registryFile));
    }
}
