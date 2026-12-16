package com.hoyin1600p.cma.edition.neoforge;

import com.hoyin1600p.cma.edition.neoforge.mixin.CreativeModeInventoryScreenAccessor;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.neoforge.client.gui.CreativeModeTabPageManager;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

/** NeoForge 26.4 creative tab page selection via {@link CreativeModeTabPageManager}. Selected by the build. */
final class NeoForgeCreativeTabs {
    private static volatile Field pagesField;
    private static volatile Field currentPageIdxField;
    private static volatile Method setPageMethod;

    private NeoForgeCreativeTabs() {
    }

    static int select(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        CreativeModeInventoryScreenAccessor accessor = (CreativeModeInventoryScreenAccessor) screen;
        CreativeModeTabPageManager pageManager = accessor.cma$pageManager();

        for (CreativeModeTab visible : pageManager.getCurrentTabs()) {
            if (visible == tab) {
                accessor.cma$selectTab(tab);
                verifySelected(tab);
                return currentPageIndex(pageManager);
            }
        }

        List<?> pages = pages(pageManager);
        for (int index = 0; index < pages.size(); index++) {
            if (pages.get(index) instanceof List<?> pageTabs && pageTabs.contains(tab)) {
                setPage(pageManager, index);
                accessor.cma$selectTab(tab);
                verifySelected(tab);
                return index;
            }
        }
        throw new IllegalStateException(tab.getDisplayName().getString() + " is not shown on any creative inventory page");
    }

    private static void verifySelected(CreativeModeTab tab) {
        if (CreativeModeInventoryScreenAccessor.cma$selectedTab() != tab) {
            throw new IllegalStateException("The creative inventory did not select " + tab.getDisplayName().getString());
        }
    }

    private static List<?> pages(CreativeModeTabPageManager pageManager) {
        try {
            Field field = pagesField;
            if (field == null) {
                field = CreativeModeTabPageManager.class.getDeclaredField("pages");
                field.setAccessible(true);
                pagesField = field;
            }
            Object value = field.get(pageManager);
            if (value instanceof List<?> list) {
                return list;
            }
            throw new IllegalStateException("Unexpected CreativeModeTabPageManager.pages type");
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unable to inspect NeoForge creative tab pages", exception);
        }
    }

    private static int currentPageIndex(CreativeModeTabPageManager pageManager) {
        try {
            Field field = currentPageIdxField;
            if (field == null) {
                field = CreativeModeTabPageManager.class.getDeclaredField("currentPageIdx");
                field.setAccessible(true);
                currentPageIdxField = field;
            }
            return field.getInt(pageManager);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unable to read NeoForge creative tab page index", exception);
        }
    }

    private static void setPage(CreativeModeTabPageManager pageManager, int index) {
        try {
            Method method = setPageMethod;
            if (method == null) {
                method = CreativeModeTabPageManager.class.getDeclaredMethod("setPage", int.class, boolean.class);
                method.setAccessible(true);
                setPageMethod = method;
            }
            method.invoke(pageManager, index, true);
        } catch (InvocationTargetException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("Failed to switch NeoForge creative tab page", cause);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unable to switch NeoForge creative tab page", exception);
        }
    }
}
