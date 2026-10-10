package com.hoyin1600p.cma.edition.screens;

import com.hoyin1600p.cma.edition.client.ClientCompat;
import net.minecraft.client.Minecraft;

public final class ScreenEpochs {
    private static final ScreenEpochTracker TRACKER = new ScreenEpochTracker();
    private ScreenEpochs() { }

    public static long current(Minecraft minecraft) {
        var screen = ClientCompat.screen(minecraft);
        return TRACKER.observe(screen, ClientCompat.overlay(minecraft), screen == null ? 0 : screen.width,
                screen == null ? 0 : screen.height, minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight());
    }
}
