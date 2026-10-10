package com.hoyin1600p.cma.edition.neoforge;

import com.hoyin1600p.cma.edition.EditionPlatform;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Optional;

@Mod(value = "cma", dist = Dist.CLIENT)
public final class CmaNeoForgeClient implements EditionPlatform {
    public CmaNeoForgeClient() {
        LoggerFactory.getLogger("cma").info("CMA 1.21.1 neoforge edition loaded");
    }

    @Override
    public String loader() { return "neoforge"; }

    @Override
    public Path gameDirectory() { return FMLPaths.GAMEDIR.get(); }

    @Override
    public Optional<String> loadedModVersion(String modId) {
        return ModList.get().getModContainerById(modId)
                .map(container -> container.getModInfo().getVersion().toString());
    }

    @Override
    public int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        throw new UnsupportedOperationException("Creative tab selection is pending the 1.21.1 action port");
    }
}
