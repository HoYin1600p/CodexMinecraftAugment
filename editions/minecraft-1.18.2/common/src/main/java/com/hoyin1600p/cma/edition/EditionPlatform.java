package com.hoyin1600p.cma.edition;

import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;

import java.nio.file.Path;
import java.util.Optional;

/** Loader-specific services used by the common edition code. */
public interface EditionPlatform {
    String loader();

    Path gameDirectory();

    Optional<String> loadedModVersion(String modId);

    /** Selects the tab and returns its zero-based page index. */
    int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab);

    default String keyModifier(KeyMapping mapping) {
        return "none";
    }

    default String keyConflictContext(KeyMapping mapping) {
        return "vanilla";
    }

    default boolean mayFly(Player player) {
        return player.getAbilities().mayfly;
    }

    default String edition() {
        return loader() + "-" + SharedConstants.getCurrentVersion().getName();
    }
}
