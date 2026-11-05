package com.hoyin1600p.cma.edition;

import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;

import java.nio.file.Path;
import java.util.Optional;

/** The few loader-specific services the shared 26.x edition needs from Fabric, Forge or NeoForge. */
public interface EditionPlatform {
    /** {@code fabric}, {@code forge} or {@code neoforge}. */
    String loader();

    Path gameDirectory();

    /** The loaded mod's version, or empty when the mod is not loaded. */
    Optional<String> loadedModVersion(String modId);

    /** Switches the creative inventory to the tab's page and selects it; returns the zero-based page index. */
    int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab);

    /** Lowercase loader modifier name; vanilla mappings have no separate modifier. */
    default String keyModifier(KeyMapping mapping) {
        return "none";
    }

    /** Loader conflict-context class name, or vanilla when contexts are not supported. */
    default String keyConflictContext(KeyMapping mapping) {
        return "vanilla";
    }

    /** Whether the player may fly; NeoForge overrides it with its creative-flight attribute check. */
    @SuppressWarnings("deprecation") // NeoForge deprecates the field in favour of the override it provides
    default boolean mayFly(Player player) {
        return player.getAbilities().mayfly;
    }

    default String edition() {
        return loader() + "-" + SharedConstants.getCurrentVersion().id();
    }
}
