package com.hoyin1600p.cma.edition.neoforge.mixin;

import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.neoforged.neoforge.client.gui.CreativeTabsScreenPage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** NeoForge 20.4.x keeps its creative tab pages list private; selectTab/selectedTab come from common CreativeTabAccessor. */
@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeModeInventoryScreenAccessor {
    @Accessor(value = "pages", remap = false)
    List<CreativeTabsScreenPage> cma$pages();
}
