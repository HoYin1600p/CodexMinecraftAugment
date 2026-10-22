package com.hoyin1600p.cma.edition.clientsettings;

import net.minecraft.client.Minecraft;

/** Rendering state is owned by LevelExtractor in Minecraft 26.2. */
public final class ClientSettingsCompat {
    private ClientSettingsCompat() { }
    public static void rebuildRenderer(Minecraft minecraft) {
        minecraft.levelExtractor.allChanged();
    }
}
