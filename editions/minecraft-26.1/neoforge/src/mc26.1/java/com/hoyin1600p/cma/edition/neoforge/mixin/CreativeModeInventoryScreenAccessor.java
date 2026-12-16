package com.hoyin1600p.cma.edition.neoforge.mixin;

import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.neoforge.client.gui.CreativeTabsScreenPage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/** NeoForge keeps its creative tab pages and tab selection private; Fabric exposes the same through its API. */
@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeModeInventoryScreenAccessor {
    @Accessor("pages")
    List<CreativeTabsScreenPage> cma$pages();

    @Invoker("selectTab")
    void cma$selectTab(CreativeModeTab tab);

    @Accessor("selectedTab")
    static CreativeModeTab cma$selectedTab() {
        throw new AssertionError("Mixin accessor was not applied");
    }
}
