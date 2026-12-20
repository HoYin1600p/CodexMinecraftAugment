package com.hoyin1600p.cma.edition.neoforge.screens;

import com.hoyin1600p.cma.edition.screens.ConfigScreenProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModList;

import java.util.Optional;

public final class NeoForgeConfigScreenProvider implements ConfigScreenProvider {
    @Override
    public String loader() {
        return "neoforge";
    }

    @Override
    public Optional<Factory> factory(String modId) {
        return ModList.get().getModContainerById(modId).flatMap(container ->
                ConfigScreenHandler.getScreenFactoryFor(container.getModInfo())
                        .map(factory -> parent -> factory.apply(Minecraft.getInstance(), parent)));
    }

    @Override
    public boolean isConfigParent(Screen screen) {
        return screen != null && screen.getClass().getName().equals("net.minecraftforge.client.gui.ModListScreen");
    }
}
