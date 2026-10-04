package com.hoyin1600p.cma.edition;

import net.minecraft.SharedConstants;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;

import java.nio.file.Path;
import java.util.Optional;

/** The few loader-specific services the shared 26.1 edition needs from Fabric or NeoForge. */
public interface EditionPlatform {
    /** {@code fabric} or {@code neoforge}. */
    String loader();

    Path gameDirectory();

    /** The loaded mod's version, or empty when the mod is not loaded. */
    Optional<String> loadedModVersion(String modId);

    /** Switches the creative inventory to the tab's page and selects it; returns the zero-based page index. */
    int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab);

    default String edition() {
        return loader() + "-" + SharedConstants.getCurrentVersion().id();
    }
}
