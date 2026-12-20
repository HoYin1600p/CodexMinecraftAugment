package com.hoyin1600p.cma.edition.mixin.screens;

import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldGenSettingsComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes package-private WorldGenSettingsComponent.settings for 1.19.2 world creation. */
@Mixin(WorldGenSettingsComponent.class)
public interface WorldGenSettingsComponentAccessor {
    @Accessor("settings")
    void cma$setSettings(WorldCreationContext settings);
}