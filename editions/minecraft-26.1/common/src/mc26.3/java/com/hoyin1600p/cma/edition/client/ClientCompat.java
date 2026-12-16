package com.hoyin1600p.cma.edition.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;

/** Minecraft 26.3 client accessors: screen, overlay, chat and HUD state moved to Gui/Hud. Selected by the build. */
public final class ClientCompat {
    private ClientCompat() {
    }

    /** Swings the main hand with the held item's attack animation, as vanilla attacks do since 26.3. */
    public static void swingMainHand(LivingEntity entity) {
        entity.swing(InteractionHand.MAIN_HAND, entity.getItemInHand(InteractionHand.MAIN_HAND).getAttackAnimation(), false);
    }

    public static Screen screen(Minecraft minecraft) {
        return minecraft.gui.screen();
    }

    public static void setScreen(Minecraft minecraft, Screen screen) {
        minecraft.gui.setScreen(screen);
    }

    public static Overlay overlay(Minecraft minecraft) {
        return minecraft.gui.overlay();
    }

    public static boolean isHudHidden(Minecraft minecraft) {
        return minecraft.gui.hud.isHidden();
    }

    public static void setHudHidden(Minecraft minecraft, boolean hidden) {
        if (minecraft.gui.hud.isHidden() != hidden) {
            minecraft.gui.hud.toggle();
        }
    }

    public static ChatComponent chat(Minecraft minecraft) {
        return minecraft.gui.hud.getChat();
    }

    public static RenderTarget mainRenderTarget(Minecraft minecraft) {
        return minecraft.gameRenderer.mainRenderTarget();
    }

    public static int renderedSections(Minecraft minecraft) {
        return minecraft.levelExtractor.countRenderedSections();
    }

    public static double mouseWindowX(Minecraft minecraft) {
        return minecraft.mouseHandler.xpos();
    }

    public static double mouseWindowY(Minecraft minecraft) {
        return minecraft.mouseHandler.ypos();
    }

    public static double mouseGuiX(Minecraft minecraft) {
        Window window = minecraft.getWindow();
        int screenWidth = window.getScreenWidth();
        return screenWidth <= 0 ? 0.0 : minecraft.mouseHandler.xpos() * window.getGuiScaledWidth() / screenWidth;
    }

    public static double mouseGuiY(Minecraft minecraft) {
        Window window = minecraft.getWindow();
        int screenHeight = window.getScreenHeight();
        return screenHeight <= 0 ? 0.0 : minecraft.mouseHandler.ypos() * window.getGuiScaledHeight() / screenHeight;
    }

    public static boolean isWidgetVisible(AbstractWidget widget) {
        return widget.visible;
    }

    public static ServerAddress serverAddress(String host, int port) {
        return new ServerAddress(host, port);
    }
}
