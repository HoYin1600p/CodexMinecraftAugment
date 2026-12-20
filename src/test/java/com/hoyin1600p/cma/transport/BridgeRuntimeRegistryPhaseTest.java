package com.hoyin1600p.cma.transport;

import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.TextComponent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BridgeRuntimeRegistryPhaseTest {
    @Test
    void classifiesNullTitleSubclassesLoadingAndCustomScreens() {
        assertEquals("in_world", BridgeRuntimeRegistry.classifyScreenClass(null));
        assertEquals("title_screen", BridgeRuntimeRegistry.classifyScreenClass(TitleScreen.class));
        assertEquals("title_screen", BridgeRuntimeRegistry.classifyScreenClass(ExtendedMenuScreen.class));
        assertEquals("world_loading", BridgeRuntimeRegistry.classifyScreenClass(ConnectScreen.class));
        assertEquals("world_loading", BridgeRuntimeRegistry.classifyScreenClass(CustomConnectScreen.class));
        assertEquals("world_loading", BridgeRuntimeRegistry.classifyScreenClass(ProgressScreen.class));
        assertEquals("world_loading", BridgeRuntimeRegistry.classifyScreenClass(CustomProgressScreen.class));
        assertEquals("world_loading", BridgeRuntimeRegistry.classifyScreenClass(LevelLoadingScreen.class));
        assertEquals("world_loading", BridgeRuntimeRegistry.classifyScreenClass(ReceivingLevelScreen.class));
        assertEquals("world_loading", BridgeRuntimeRegistry.classifyScreenClass(CustomReceivingLevelScreen.class));
        assertEquals("screen:CustomModScreen", BridgeRuntimeRegistry.classifyScreenClass(CustomModScreen.class));
    }

    private static final class ExtendedMenuScreen extends TitleScreen {
    }

    // ConnectScreen(Screen) is private on 1.18.2, so this covers the hierarchy name fallback.
    private static final class CustomConnectScreen extends Screen {
        private CustomConnectScreen() {
            super(new TextComponent("connect"));
        }
    }

    private static final class CustomProgressScreen extends ProgressScreen {
        private CustomProgressScreen() {
            super(false);
        }
    }

    private static final class CustomReceivingLevelScreen extends ReceivingLevelScreen {
    }

    private static final class CustomModScreen extends Screen {
        private CustomModScreen() {
            super(new TextComponent("custom"));
        }
    }
}
