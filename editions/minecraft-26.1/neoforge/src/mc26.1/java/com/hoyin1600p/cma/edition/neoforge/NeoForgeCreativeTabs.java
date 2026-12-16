package com.hoyin1600p.cma.edition.neoforge;

import com.hoyin1600p.cma.edition.neoforge.mixin.CreativeModeInventoryScreenAccessor;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.neoforge.client.gui.CreativeTabsScreenPage;

import java.util.List;

/** NeoForge 26.1-26.3 creative tab page selection via {@link CreativeTabsScreenPage}. Selected by the build. */
final class NeoForgeCreativeTabs {
    private NeoForgeCreativeTabs() {
    }

    static int select(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        CreativeModeInventoryScreenAccessor accessor = (CreativeModeInventoryScreenAccessor) screen;
        List<CreativeTabsScreenPage> pages = accessor.cma$pages();
        for (int index = 0; index < pages.size(); index++) {
            CreativeTabsScreenPage page = pages.get(index);
            if (page.getVisibleTabs().contains(tab)) {
                screen.setCurrentPage(page);
                accessor.cma$selectTab(tab);
                if (CreativeModeInventoryScreenAccessor.cma$selectedTab() != tab) {
                    throw new IllegalStateException("The creative inventory did not select " + tab.getDisplayName().getString());
                }
                return index;
            }
        }
        throw new IllegalStateException(tab.getDisplayName().getString() + " is not shown on any creative inventory page");
    }
}
