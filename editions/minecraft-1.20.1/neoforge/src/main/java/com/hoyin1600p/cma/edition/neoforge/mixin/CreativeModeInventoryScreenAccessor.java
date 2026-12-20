package com.hoyin1600p.cma.edition.neoforge.mixin;

import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraftforge.client.gui.CreativeTabsScreenPage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** NeoForge 47.1 keeps Forge 47's private creative tab pages list. */
@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeModeInventoryScreenAccessor {
    @Accessor(value = "pages", remap = false)
    List<CreativeTabsScreenPage> cma$pages();
}
