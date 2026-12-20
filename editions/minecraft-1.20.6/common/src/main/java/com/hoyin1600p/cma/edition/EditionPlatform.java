package com.hoyin1600p.cma.edition;

import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTab;

import java.nio.file.Path;
import java.util.Optional;

/** Loader services used by the shared client code. */
public interface EditionPlatform {
    String loader();
    Path gameDirectory();
    Optional<String> loadedModVersion(String modId);
    int selectCreativeTab(CreativeModeInventoryScreen screen, CreativeModeTab tab);

    default String keyModifier(KeyMapping mapping) { return "none"; }
    default String keyConflictContext(KeyMapping mapping) { return "vanilla"; }
    /** Whether the player may fly; NeoForge overrides it with its creative-flight attribute check. */
    @SuppressWarnings("deprecation") // NeoForge deprecates the field in favour of the override it provides
    default boolean mayFly(Player player) { return player.getAbilities().mayfly; }
    default String edition() { return loader() + "-" + SharedConstants.getCurrentVersion().getName(); }
}
