package com.hoyin1600p.cma.edition.fabric.screens;

import com.hoyin1600p.cma.edition.screens.ConfigScreenProvider;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.Screen;

import java.util.Optional;

/**
 * Fabric has no built-in config screens; mods register them with Mod Menu. Without Mod Menu installed every mod
 * reports config_unavailable. Mod Menu classes are only touched through {@link ModMenuConfigScreens}, which is not
 * loaded unless Mod Menu is present.
 */
public final class FabricConfigScreenProvider implements ConfigScreenProvider {
    private static final String MOD_MENU = "modmenu";

    @Override
    public String loader() {
        return "fabric";
    }

    @Override
    public Optional<Factory> factory(String modId) {
        if (!FabricLoader.getInstance().isModLoaded(MOD_MENU)) {
            return Optional.empty();
        }
        return ModMenuConfigScreens.factory(modId);
    }

    @Override
    public boolean isConfigParent(Screen screen) {
        return screen != null && screen.getClass().getName().equals("com.terraformersmc.modmenu.gui.ModsScreen");
    }
}
