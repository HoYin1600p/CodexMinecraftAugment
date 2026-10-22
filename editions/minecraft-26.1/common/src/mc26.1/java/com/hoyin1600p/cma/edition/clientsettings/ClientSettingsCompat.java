package com.hoyin1600p.cma.edition.clientsettings;

import net.minecraft.client.Minecraft;

/** Rendering state is owned by LevelRenderer in Minecraft 26.1. */
public final class ClientSettingsCompat {
    private ClientSettingsCompat() { }
    public static void rebuildRenderer(Minecraft minecraft) {
        minecraft.levelRenderer.allChanged();
    }
}
