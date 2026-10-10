package com.hoyin1600p.cma.edition.fabric;

import com.hoyin1600p.cma.edition.EditionPlatform;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Optional;

public final class CmaFabricClient implements ClientModInitializer, EditionPlatform {
    @Override
    public void onInitializeClient() {
        LoggerFactory.getLogger("cma").info("CMA 1.21.1 fabric edition loaded");
    }

    @Override
    public String loader() { return "fabric"; }

    @Override
    public Path gameDirectory() { return FabricLoader.getInstance().getGameDir(); }

    @Override
    public Optional<String> loadedModVersion(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(container -> container.getMetadata().getVersion().getFriendlyString());
    }

    @Override
    public int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        throw new UnsupportedOperationException("Creative tab selection is pending the 1.21.1 action port");
    }
}
