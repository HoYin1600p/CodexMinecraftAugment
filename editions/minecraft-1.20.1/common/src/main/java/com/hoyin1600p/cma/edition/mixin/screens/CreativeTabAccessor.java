package com.hoyin1600p.cma.edition.mixin.screens;

import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeTabAccessor {
    @Invoker("selectTab")
    void cma$selectTab(CreativeModeTab tab);

    @Accessor("selectedTab")
    static CreativeModeTab cma$selectedTab() {
        throw new AssertionError("Mixin accessor was not applied");
    }
}
