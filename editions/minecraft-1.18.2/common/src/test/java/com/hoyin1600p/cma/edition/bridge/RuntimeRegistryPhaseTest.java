package com.hoyin1600p.cma.edition.bridge;

import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
