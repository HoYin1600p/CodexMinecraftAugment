package com.hoyin1600p.cma.edition.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;

/** Minecraft 26.1 client accessors whose location changed in 26.2. Selected by the build from minecraft_version. */
public final class ClientCompat {
    private ClientCompat() {
    }

    /** Swings the main hand; the animation argument added to swing in 26.3 does not exist here. */
    public static void swingMainHand(LivingEntity entity) {
        entity.swing(InteractionHand.MAIN_HAND);
    }

    public static Screen screen(Minecraft minecraft) {
        return minecraft.screen;
    }

    public static void setScreen(Minecraft minecraft, Screen screen) {
        minecraft.setScreen(screen);
    }

    public static Overlay overlay(Minecraft minecraft) {
        return minecraft.getOverlay();
    }

    public static boolean isHudHidden(Minecraft minecraft) {
        return minecraft.options.hideGui;
    }

    public static void setHudHidden(Minecraft minecraft, boolean hidden) {
        minecraft.options.hideGui = hidden;
    }

    public static ChatComponent chat(Minecraft minecraft) {
        return minecraft.gui.getChat();
    }

    public static RenderTarget mainRenderTarget(Minecraft minecraft) {
        return minecraft.getMainRenderTarget();
    }

    public static int renderedSections(Minecraft minecraft) {
        return minecraft.levelRenderer.countRenderedSections();
    }
}
