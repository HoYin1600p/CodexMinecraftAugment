package com.hoyin1600p.cma.edition.mixin.screens;

import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldGenSettingsComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes CreateWorldScreen fields without referencing CreateWorldScreenMixin from non-mixin code. */
@Mixin(CreateWorldScreen.class)
public interface CreateWorldScreenAccessor {
    @Accessor("resultFolder")
    String cma$resultFolder();

    @Accessor("worldGenSettingsComponent")
    WorldGenSettingsComponent cma$worldGenSettingsComponent();
}