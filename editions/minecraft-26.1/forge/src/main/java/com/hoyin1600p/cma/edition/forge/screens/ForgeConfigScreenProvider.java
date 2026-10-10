package com.hoyin1600p.cma.edition.forge.screens;

import com.hoyin1600p.cma.edition.screens.ConfigScreenProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModList;

import java.util.Optional;

public final class ForgeConfigScreenProvider implements ConfigScreenProvider {
    @Override public String loader() { return "forge"; }

    @Override public Optional<Factory> factory(String modId) {
        return ModList.getModContainerById(modId).flatMap(container ->
                container.getCustomExtension(ConfigScreenHandler.ConfigScreenFactory.class)
                        .map(factory -> parent -> factory.screenFunction().apply(Minecraft.getInstance(), parent)));
    }

    @Override public boolean isConfigParent(Screen screen) {
        return screen != null && screen.getClass().getName().equals("net.minecraftforge.client.gui.ModListScreen");
    }
}
