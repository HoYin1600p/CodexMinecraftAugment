package com.hoyin1600p.cma.edition.forge;

import com.hoyin1600p.cma.edition.EditionPlatform;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Optional;

public final class CmaForgeClient implements EditionPlatform {
    public static void initialize() {
        new CmaForgeClient();
    }

    public CmaForgeClient() {
        LoggerFactory.getLogger("cma").info("CMA 1.21.1 forge edition loaded");
    }

    @Override
    public String loader() { return "forge"; }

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
