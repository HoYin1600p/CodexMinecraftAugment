package com.hoyin1600p.cma.edition.neoforge.screens;

import com.hoyin1600p.cma.edition.screens.ConfigScreenProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

import java.util.Optional;

public final class NeoForgeConfigScreenProvider implements ConfigScreenProvider {
    @Override public String loader() { return "neoforge"; }

    @Override public Optional<Factory> factory(String modId) {
        // NeoForge 20.6.x passes the Minecraft instance; 21.x switched the first parameter to the mod container.
        return ModList.get().getModContainerById(modId).flatMap(container ->
                container.getCustomExtension(IConfigScreenFactory.class)
                        .map(factory -> parent -> factory.createScreen(Minecraft.getInstance(), parent)));
    }

    @Override public boolean isConfigParent(Screen screen) {
        if (screen == null) return false;
        String name = screen.getClass().getName();
        return name.equals("net.neoforged.neoforge.client.gui.ModListScreen")
                || name.equals("net.neoforged.neoforge.client.gui.modlist.ModListScreen");
    }
}
