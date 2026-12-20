package com.hoyin1600p.cma.edition.forge.mixin;

import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Forge 1.19.2 stores the active creative tab page in a private static int field. */
@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeModeInventoryScreenAccessor {
    @Accessor(value = "tabPage", remap = false)
    static void cma$setTabPage(int tabPage) {
        throw new AssertionError();
    }
}