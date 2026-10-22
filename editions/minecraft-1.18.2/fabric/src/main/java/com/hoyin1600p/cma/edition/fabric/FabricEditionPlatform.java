package com.hoyin1600p.cma.edition.fabric;

import com.hoyin1600p.cma.edition.EditionPlatform;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;

import java.nio.file.Path;
import java.util.Optional;

public final class FabricEditionPlatform implements EditionPlatform {
    @Override
    public String loader() {
        return "fabric";
    }

    @Override
    public Path gameDirectory() {
        return FabricLoader.getInstance().getGameDir();
    }

    @Override
    public Optional<String> loadedModVersion(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(container -> container.getMetadata().getVersion().getFriendlyString());
    }

    @Override
    public int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        ((com.hoyin1600p.cma.edition.mixin.screens.CreativeTabAccessor) screen).cma$selectTab(tab);
        if (com.hoyin1600p.cma.edition.mixin.screens.CreativeTabAccessor.cma$selectedTab() != tab.getId()) {
            throw new IllegalStateException("Creative inventory did not select " + tab.getDisplayName().getString());
        }
        return 0;
    }
}
