package com.hoyin1600p.cma.inventory;

import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * Dependency-optional adapter for the Sophisticated Storage crafting upgrade tab. Its synchronized slots live outside
 * the inherited {@code menu.slots} list, so they are enumerated through a fixed allowlist: the exact storage menu
 * hierarchy, public zero-argument menu and upgrade-container methods, and only the open crafting tab. Every slot must
 * report a dynamic {@code Slot.index} beyond the base slots that {@code menu.getSlot(index)} maps back to the same
 * object; no index is ever guessed or probed. Any mismatch exposes no extra slots and reports why.
 *
 * <p>Sophisticated menus also leave some synchronized storage slots out of {@code menu.slots}, so list positions differ
 * from wire IDs. For any menu extending the allowlisted menu base, base slots are therefore identified by their
 * {@code Slot.index} as well, validated the same way; a mismatch keeps them listed but disables clicks. Other menus
 * keep their list-position IDs unchanged.
 */
final class SophisticatedCraftingSlots {
    static final String ADAPTER = "sophisticated_crafting";
    static final String NOT_APPLICABLE = "not_applicable";
    static final String NO_OPEN_TAB = "no_open_tab";
    static final String TAB_CLOSED = "tab_closed";
    static final String UNSUPPORTED_TAB = "unsupported_tab";
    static final String EXPOSED = "exposed";
    static final String UNAVAILABLE = "unavailable";
    static final int CRAFTING_INPUTS = 9;
    /** Sophisticated moves the slots of a closed tab to this x coordinate. */
    static final int HIDDEN_X = -1000;

    private static final Resolution NOT_SOPHISTICATED = new Resolution(NOT_APPLICABLE, "", List.of());

    private static final class Production {
        private static final SophisticatedCraftingSlots INSTANCE = new SophisticatedCraftingSlots(
                "net.p3pp3rf1y.sophisticatedstorage.common.gui.StorageContainerMenu",
                "net.p3pp3rf1y.sophisticatedcore.common.gui.StorageContainerMenuBase",
                AbstractContainerMenu.class,
                "net.p3pp3rf1y.sophisticatedcore.upgrades.crafting.CraftingUpgradeContainer"
        );
    }

    private final String storageMenuClass;
    private final String menuBaseClass;
    private final Class<?> menuRoot;
    private final String craftingClass;
    private final ClassValue<MenuBinding> menuBindings = new ClassValue<>() {
        @Override
        protected MenuBinding computeValue(Class<?> type) {
            try {
                return bindMenu(type);
            } catch (RuntimeException | LinkageError exception) {
                return MenuBinding.failed(unavailable("menu API lookup failed: " + exception.getClass().getSimpleName()));
            }
        }
    };
    private final ClassValue<TabBinding> tabBindings = new ClassValue<>() {
        @Override
        protected TabBinding computeValue(Class<?> type) {
            try {
                return bindTab(type);
            } catch (RuntimeException | LinkageError exception) {
                return TabBinding.failed(unavailable("tab API lookup failed: " + exception.getClass().getSimpleName()));
            }
        }
    };

    SophisticatedCraftingSlots(String storageMenuClass, String menuBaseClass, Class<?> menuRoot, String craftingClass) {
        this.storageMenuClass = storageMenuClass;
        this.menuBaseClass = menuBaseClass;
        this.menuRoot = menuRoot;
        this.craftingClass = craftingClass;
    }

    static Resolution resolve(AbstractContainerMenu menu) {
        return Production.INSTANCE.resolve(menu, menu.slots, menu::getSlot);
    }

    Resolution resolve(Object menu, List<Slot> baseSlots, IntFunction<Slot> lookup) {
        MenuBinding menuBinding = menuBindings.get(menu.getClass());
        List<BaseSlot> base = new ArrayList<>(baseSlots.size());
        if (menuBinding.failure() == NOT_SOPHISTICATED) {
            for (int position = 0; position < baseSlots.size(); position++) {
                base.add(new BaseSlot(position, baseSlots.get(position)));
            }
            return new Resolution(NOT_APPLICABLE, "", List.copyOf(base), true, List.of());
        }
        String baseError = indexBase(baseSlots, lookup, base);
        if (baseError != null) {
            return new Resolution(UNAVAILABLE, baseError + "; clicks disabled", List.copyOf(base), false, List.of());
        }
        Resolution tab = resolveTab(menuBinding, menu, base, lookup);
        return new Resolution(tab.status(), tab.reason(), List.copyOf(base), true, tab.slots());
    }

    /** Lists base slots by their synchronized {@code Slot.index}; returns why the mapping is unsafe, or {@code null}. */
    static String indexBase(List<Slot> baseSlots, IntFunction<Slot> lookup, List<BaseSlot> base) {
        Set<Integer> ids = new HashSet<>();
        String error = null;
        for (Slot slot : baseSlots) {
            int index = slot.index;
            base.add(new BaseSlot(index, slot));
            if (error != null) {
                continue;
            }
            if (!ids.add(index)) {
                error = "duplicate base slot ID " + index;
            } else if (lookupSafely(lookup, index) != slot) {
                error = "menu.getSlot(" + index + ") is not the listed base slot";
            }
        }
        return error;
    }

    private Resolution resolveTab(MenuBinding menuBinding, Object menu, List<BaseSlot> base, IntFunction<Slot> lookup) {
        if (menuBinding.failure() != null) {
            return menuBinding.failure();
        }
        Object openContainer;
        int totalSlots;
        try {
            Object value = menuBinding.getOpenContainer().invoke(menu);
            if (!(value instanceof Optional<?> optional)) {
                return unavailable("getOpenContainer() returned no Optional");
            }
            totalSlots = (Integer) menuBinding.getTotalSlotsNumber().invoke(menu);
            if (optional.isEmpty()) {
                return new Resolution(NO_OPEN_TAB, "no upgrade tab is open", List.of());
            }
            openContainer = optional.get();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            return unavailable("menu API call failed: " + exception.getClass().getSimpleName());
        }

        TabBinding tabBinding = tabBindings.get(openContainer.getClass());
        if (tabBinding.failure() != null) {
            return tabBinding.failure();
        }
        boolean open;
        Object tabSlots;
        Object recipeSlots;
        try {
            open = (Boolean) tabBinding.isOpen().invoke(openContainer);
            tabSlots = tabBinding.getSlots().invoke(openContainer);
            recipeSlots = tabBinding.getRecipeSlots().invoke(openContainer);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            return unavailable("crafting tab API call failed: " + exception.getClass().getSimpleName());
        }
        if (!(tabSlots instanceof List<?> tabList) || !(recipeSlots instanceof List<?> recipeList)) {
            return unavailable("crafting tab returned no slot lists");
        }
        return validate(base, totalSlots, lookup, open, tabList, recipeList);
    }

    static Resolution validate(List<BaseSlot> baseSlots, int totalSlots, IntFunction<Slot> lookup, boolean open,
                               List<?> tabSlots, List<?> recipeSlots) {
        if (!open) {
            return new Resolution(TAB_CLOSED, "crafting tab is closed; its slots are hidden", List.of());
        }
        if (tabSlots.size() != CRAFTING_INPUTS + 1 || recipeSlots.size() != CRAFTING_INPUTS) {
            return unavailable("unexpected crafting layout: " + tabSlots.size() + " slots, "
                    + recipeSlots.size() + " recipe slots");
        }
        int baseCount = baseSlots.size();
        if (totalSlots < baseCount + tabSlots.size()) {
            return unavailable("menu reports " + totalSlots + " total slots for " + baseCount + " base slots");
        }
        Set<Slot> base = identitySet();
        Set<Integer> baseIds = new HashSet<>();
        for (BaseSlot slot : baseSlots) {
            base.add(slot.slot());
            baseIds.add(slot.menuSlot());
        }
        Set<Slot> recipe = identitySet();
        for (Object value : recipeSlots) {
            if (!(value instanceof Slot slot) || !recipe.add(slot)) {
                return unavailable("invalid or duplicate recipe slot");
            }
        }

        Set<Slot> seen = identitySet();
        Set<Integer> indexes = new HashSet<>();
        List<ExtraSlot> extras = new ArrayList<>(tabSlots.size());
        int hidden = 0;
        for (Object value : tabSlots) {
            if (!(value instanceof Slot slot)) {
                return unavailable("crafting tab contains a non-slot entry");
            }
            if (!seen.add(slot)) {
                return unavailable("duplicate crafting slot identity");
            }
            if (base.contains(slot)) {
                return unavailable("crafting slot is already a base menu slot");
            }
            int index = slot.index;
            if (index < 0 || index >= totalSlots || baseIds.contains(index)) {
                return unavailable("crafting slot ID " + index + " is outside the extra slot range");
            }
            if (!indexes.add(index)) {
                return unavailable("duplicate crafting slot ID " + index);
            }
            if (lookupSafely(lookup, index) != slot) {
                return unavailable("menu.getSlot(" + index + ") is not the crafting slot");
            }
            if (slot.x <= HIDDEN_X || !active(slot)) {
                hidden++;
            }
            extras.add(new ExtraSlot(index, slot, recipe.contains(slot) ? "crafting_input" : "crafting_output"));
        }
        if (!seen.containsAll(recipe)) {
            return unavailable("recipe slots are not part of the crafting tab");
        }
        if (hidden == extras.size()) {
            return new Resolution(TAB_CLOSED, "crafting tab slots are hidden", List.of());
        }
        if (hidden > 0) {
            return unavailable("crafting tab slots are partially hidden");
        }
        extras.sort(Comparator.comparingInt(ExtraSlot::menuSlot));
        return new Resolution(EXPOSED, "open crafting tab: 9 inputs and 1 result", List.copyOf(extras));
    }

    private MenuBinding bindMenu(Class<?> type) {
        Class<?> storage = null;
        Class<?> base = null;
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (storageMenuClass.equals(current.getName())) {
                storage = current;
            } else if (menuBaseClass.equals(current.getName())) {
                base = current;
            }
        }
        if (base == null) {
            return MenuBinding.failed(NOT_SOPHISTICATED);
        }
        if (storage == null || storage.getSuperclass() != base || base.getSuperclass() != menuRoot) {
            return MenuBinding.failed(unavailable("unrecognized Sophisticated menu hierarchy " + type.getName()));
        }
        Method getOpenContainer = publicMethod(base, "getOpenContainer");
        Method getTotalSlotsNumber = publicMethod(base, "getTotalSlotsNumber");
        if (getOpenContainer == null || getOpenContainer.getReturnType() != Optional.class) {
            return MenuBinding.failed(unavailable("incompatible API: getOpenContainer() missing or changed"));
        }
        if (getTotalSlotsNumber == null || getTotalSlotsNumber.getReturnType() != int.class) {
            return MenuBinding.failed(unavailable("incompatible API: getTotalSlotsNumber() missing or changed"));
        }
        return new MenuBinding(getOpenContainer, getTotalSlotsNumber, null);
    }

    private TabBinding bindTab(Class<?> type) {
        if (!craftingClass.equals(type.getName())) {
            return TabBinding.failed(new Resolution(UNSUPPORTED_TAB,
                    "open tab " + type.getSimpleName() + " is not the crafting upgrade; its slots are not exposed",
                    List.of()));
        }
        Method isOpen = publicMethod(type, "isOpen");
        Method getSlots = publicMethod(type, "getSlots");
        Method getRecipeSlots = publicMethod(type, "getRecipeSlots");
        if (isOpen == null || isOpen.getReturnType() != boolean.class
                || getSlots == null || !List.class.isAssignableFrom(getSlots.getReturnType())
                || getRecipeSlots == null || !List.class.isAssignableFrom(getRecipeSlots.getReturnType())) {
            return TabBinding.failed(unavailable("incompatible crafting tab API"));
        }
        return new TabBinding(isOpen, getSlots, getRecipeSlots, null);
    }

    private static Method publicMethod(Class<?> type, String name) {
        try {
            Method method = type.getMethod(name);
            return Modifier.isStatic(method.getModifiers()) ? null : method;
        } catch (NoSuchMethodException exception) {
            return null;
        }
    }

    private static Slot lookupSafely(IntFunction<Slot> lookup, int index) {
        try {
            return lookup.apply(index);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static boolean active(Slot slot) {
        try {
            return slot.isActive();
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static Set<Slot> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static Resolution unavailable(String reason) {
        return new Resolution(UNAVAILABLE, reason, List.of());
    }

    record ExtraSlot(int menuSlot, Slot slot, String role) {
    }

    record BaseSlot(int menuSlot, Slot slot) {
    }

    /**
     * Base slots with their wire IDs, whether those IDs are safe to click, and the validated visible extra slots.
     */
    record Resolution(String status, String reason, List<BaseSlot> base, boolean clickable, List<ExtraSlot> slots) {
        Resolution(String status, String reason, List<ExtraSlot> slots) {
            this(status, reason, List.of(), true, slots);
        }

        /**
         * The validated slot a click with this wire ID reaches, or {@code null}; hidden, unvalidated or ambiguously
         * mapped slots are never returned.
         */
        Slot slotFor(int menuSlot) {
            if (!clickable) {
                return null;
            }
            for (BaseSlot slot : base) {
                if (slot.menuSlot() == menuSlot) {
                    return slot.slot();
                }
            }
            for (ExtraSlot extra : slots) {
                if (extra.menuSlot() == menuSlot) {
                    return extra.slot();
                }
            }
            return null;
        }

        InventorySnapshot.SlotCoverage coverage() {
            return NOT_APPLICABLE.equals(status)
                    ? InventorySnapshot.SlotCoverage.notApplicable()
                    : new InventorySnapshot.SlotCoverage(ADAPTER, status, reason, slots.size());
        }
    }

    private record MenuBinding(Method getOpenContainer, Method getTotalSlotsNumber, Resolution failure) {
        static MenuBinding failed(Resolution failure) {
            return new MenuBinding(null, null, failure);
        }
    }

    private record TabBinding(Method isOpen, Method getSlots, Method getRecipeSlots, Resolution failure) {
        static TabBinding failed(Resolution failure) {
            return new TabBinding(null, null, null, failure);
        }
    }
}
