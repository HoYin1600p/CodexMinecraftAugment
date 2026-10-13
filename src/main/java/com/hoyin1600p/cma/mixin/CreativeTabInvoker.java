package com.hoyin1600p.cma.mixin;

import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets {@code screen.creative_tab} switch tabs through the screen's own selection code. */
@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeTabInvoker {
    @Invoker("selectTab")
    void cma$selectTab(CreativeModeTab tab);

    @Accessor("selectedTab")
    static int cma$selectedTab() {
        throw new AssertionError();
    }
}
