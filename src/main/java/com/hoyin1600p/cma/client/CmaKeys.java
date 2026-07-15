package com.hoyin1600p.cma.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.ClientRegistry;

public final class CmaKeys {
    public static final KeyMapping EMERGENCY_RESET = new KeyMapping(
            "key.cma.emergency_reset",
            InputConstants.UNKNOWN.getValue(),
            "key.categories.cma"
    );

    private CmaKeys() {
    }

    public static void register() {
        ClientRegistry.registerKeyBinding(EMERGENCY_RESET);
    }
}
