package com.hoyin1600p.cma.edition.neoforge.mixin;

import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.neoforge.client.gui.CreativeModeTabPageManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** NeoForge 26.4 replaced {@code List<CreativeTabsScreenPage>} with {@link CreativeModeTabPageManager}. */
@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeModeInventoryScreenAccessor {
    @Accessor("pages")
    CreativeModeTabPageManager cma$pageManager();

    @Invoker("selectTab")
    void cma$selectTab(CreativeModeTab tab);

    @Accessor("selectedTab")
    static CreativeModeTab cma$selectedTab() {
        throw new AssertionError("Mixin accessor was not applied");
    }
}
