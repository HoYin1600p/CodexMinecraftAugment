package com.hoyin1600p.cma.edition.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;

/** Minecraft 1.18.2 client accessors with the same surface as the modern edition. */
public final class ClientCompat {
    /** 1.18.2 reads synchronously on the render thread; image encoding stays on the caller's worker. */
    public static void takeScreenshot(RenderTarget target, java.util.function.Consumer<com.mojang.blaze3d.platform.NativeImage> consumer) {
        consumer.accept(net.minecraft.client.Screenshot.takeScreenshot(target));
    }
    private ClientCompat() {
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
        return minecraft.levelRenderer.countRenderedChunks();
    }
}
