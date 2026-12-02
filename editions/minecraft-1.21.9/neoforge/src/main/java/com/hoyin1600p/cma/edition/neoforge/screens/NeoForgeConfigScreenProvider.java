package com.hoyin1600p.cma.edition.neoforge.screens;

import com.hoyin1600p.cma.edition.screens.ConfigScreenProvider;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

import java.util.Optional;

public final class NeoForgeConfigScreenProvider implements ConfigScreenProvider {
    @Override public String loader() { return "neoforge"; }

    @Override public Optional<Factory> factory(String modId) {
        return ModList.get().getModContainerById(modId).flatMap(container ->
                container.getCustomExtension(IConfigScreenFactory.class)
                        .map(factory -> parent -> factory.createScreen(container, parent)));
    }

    @Override public boolean isConfigParent(Screen screen) {
        if (screen == null) return false;
        // The loader's Mods screen moved packages in 26.2; no version-specific linkage is needed here.
        String name = screen.getClass().getName();
        return name.equals("net.neoforged.neoforge.client.gui.ModListScreen")
                || name.equals("net.neoforged.neoforge.client.gui.modlist.ModListScreen");
    }
}
