package com.hoyin1600p.cma.inventory;

import net.minecraft.world.inventory.Slot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SophisticatedCraftingSlotsTest {
    public static class FakeRoot {
    }

    public static class FakeMenuBase extends FakeRoot {
        Object open;
        int total;

        public Optional<Object> getOpenContainer() {
            return Optional.ofNullable(open);
        }

        public int getTotalSlotsNumber() {
            return total;
        }
    }

    public static class FakeStorageMenu extends FakeMenuBase {
    }

    public static class FakeOtherMenu extends FakeMenuBase {
    }

    public static class FakeOldMenuBase extends FakeRoot {
    }

    public static class FakeOldStorageMenu extends FakeOldMenuBase {
    }

    public static class FakeUpgradeBase {
        boolean open = true;
        List<Slot> slots = new ArrayList<>();

        public List<Slot> getSlots() {
            return slots;
        }

        public boolean isOpen() {
            return open;
        }
    }

    public static class FakeCrafting extends FakeUpgradeBase {
        public List<Slot> getRecipeSlots() {
            return slots.subList(0, Math.min(9, slots.size()));
        }
    }

    public static class FakeStonecutter extends FakeUpgradeBase {
    }

    private static final SophisticatedCraftingSlots ADAPTER = new SophisticatedCraftingSlots(
            FakeStorageMenu.class.getName(), FakeMenuBase.class.getName(), FakeRoot.class,
            FakeCrafting.class.getName());

    private final List<Slot> base = new ArrayList<>();
    private final Map<Integer, Slot> lookup = new HashMap<>();

    private static Slot slot(int index, int x) {
        Slot slot = new Slot(null, 0, x, 20);
        slot.index = index;
        return slot;
    }

    private void base(int count) {
        for (int index = 0; index < count; index++) {
            Slot slot = slot(index, 8);
            base.add(slot);
            lookup.put(index, slot);
        }
    }

    private FakeCrafting crafting(int firstId, int x) {
        FakeCrafting crafting = new FakeCrafting();
        for (int offset = 0; offset < 10; offset++) {
            Slot slot = slot(firstId + offset, x);
            crafting.slots.add(slot);
            lookup.put(firstId + offset, slot);
        }
        return crafting;
    }

    private SophisticatedCraftingSlots.Resolution resolve(SophisticatedCraftingSlots adapter, Object menu) {
        return adapter.resolve(menu, base, lookup::get);
    }

    private FakeStorageMenu menu(Object open, int total) {
        FakeStorageMenu menu = new FakeStorageMenu();
        menu.open = open;
        menu.total = total;
        return menu;
    }

    @Test
    void openCraftingTabExposesNineInputsAndResultWithDynamicIds() {
        base(40);
        FakeCrafting crafting = crafting(44, 30);

        SophisticatedCraftingSlots.Resolution resolution = resolve(ADAPTER, menu(crafting, 60));

        assertEquals(SophisticatedCraftingSlots.EXPOSED, resolution.status());
        assertEquals(10, resolution.slots().size());
        for (int offset = 0; offset < 10; offset++) {
            SophisticatedCraftingSlots.ExtraSlot extra = resolution.slots().get(offset);
            assertEquals(44 + offset, extra.menuSlot());
            assertSame(crafting.slots.get(offset), extra.slot());
            assertEquals(offset < 9 ? "crafting_input" : "crafting_output", extra.role());
        }
        assertEquals(10, resolution.coverage().extraSlots());
        assertEquals(40, base.size());
    }

    @Test
    void shiftedIdsAreTakenFromSlotsNotOffsets() {
        base(63);
        FakeCrafting crafting = crafting(71, 30);

        SophisticatedCraftingSlots.Resolution resolution = resolve(ADAPTER, menu(crafting, 90));

        assertEquals(SophisticatedCraftingSlots.EXPOSED, resolution.status());
        assertSame(crafting.slots.get(9), resolution.slotFor(80));
        assertNull(resolution.slotFor(70));
        assertNull(resolution.slotFor(81));
    }

    @Test
    void closedOrHiddenTabsExposeNothingAndCannotBeClicked() {
        base(40);
        FakeCrafting closed = crafting(44, 30);
        closed.open = false;
        SophisticatedCraftingSlots.Resolution closedResolution = resolve(ADAPTER, menu(closed, 60));
        assertEquals(SophisticatedCraftingSlots.TAB_CLOSED, closedResolution.status());
        assertNull(closedResolution.slotFor(44));

        FakeCrafting hidden = crafting(44, SophisticatedCraftingSlots.HIDDEN_X);
        SophisticatedCraftingSlots.Resolution hiddenResolution = resolve(ADAPTER, menu(hidden, 60));
        assertEquals(SophisticatedCraftingSlots.TAB_CLOSED, hiddenResolution.status());
        assertTrue(hiddenResolution.slots().isEmpty());

        FakeCrafting partial = crafting(44, 30);
        Slot moved = slot(53, SophisticatedCraftingSlots.HIDDEN_X);
        partial.slots.set(9, moved);
        lookup.put(53, moved);
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, resolve(ADAPTER, menu(partial, 60)).status());
    }

    @Test
    void noOpenTabAndOtherTabsAreReportedWithoutSlots() {
        base(40);
        assertEquals(SophisticatedCraftingSlots.NO_OPEN_TAB, resolve(ADAPTER, menu(null, 40)).status());

        SophisticatedCraftingSlots.Resolution other = resolve(ADAPTER, menu(new FakeStonecutter(), 50));
        assertEquals(SophisticatedCraftingSlots.UNSUPPORTED_TAB, other.status());
        assertTrue(other.slots().isEmpty());
        assertEquals("sophisticated_crafting", other.coverage().adapter());
    }

    @Test
    void vanillaMenusAreNotApplicableAndKeepTheirFingerprint() {
        base(46);
        SophisticatedCraftingSlots.Resolution resolution = resolve(ADAPTER, new FakeRoot());

        assertEquals(SophisticatedCraftingSlots.NOT_APPLICABLE, resolution.status());
        assertTrue(resolution.slots().isEmpty());
        assertTrue(!resolution.coverage().applicable());
        assertEquals(46, resolution.base().size());
        assertEquals(45, resolution.base().get(45).menuSlot());
        assertSame(base.get(45), resolution.slotFor(45));
        assertNull(resolution.slotFor(46));
        StringBuilder fingerprint = new StringBuilder("base");
        InventoryService.appendFingerprintCoverage(fingerprint, resolution.coverage());
        assertEquals("base", fingerprint.toString());
    }

    @Test
    void omittedNoSortSlotShiftsBaseIdsAndClicksReachTheListedSlot() {
        // Sophisticated keeps no-sort storage slot 0 synchronized but out of menu.slots.
        Slot omitted = slot(0, 8);
        lookup.put(0, omitted);
        for (int index = 1; index <= 40; index++) {
            Slot slot = slot(index, 8);
            base.add(slot);
            lookup.put(index, slot);
        }
        FakeCrafting crafting = crafting(45, 30);

        SophisticatedCraftingSlots.Resolution resolution = resolve(ADAPTER, menu(crafting, 60));

        assertEquals(SophisticatedCraftingSlots.EXPOSED, resolution.status());
        assertTrue(resolution.clickable());
        for (int position = 0; position < base.size(); position++) {
            SophisticatedCraftingSlots.BaseSlot listed = resolution.base().get(position);
            assertSame(base.get(position), listed.slot());
            assertEquals(position + 1, listed.menuSlot());
            assertSame(listed.slot(), resolution.slotFor(listed.menuSlot()));
        }
        assertNull(resolution.slotFor(0));
        assertSame(crafting.slots.get(0), resolution.slotFor(45));
    }

    @Test
    void mismatchedOrDuplicateBaseIdsFailClosed() {
        base(40);
        Slot stale = base.get(7);
        lookup.put(7, slot(7, 8));
        SophisticatedCraftingSlots.Resolution mismatch = resolve(ADAPTER, menu(crafting(44, 30), 60));
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, mismatch.status());
        assertEquals(40, mismatch.base().size());
        assertTrue(!mismatch.clickable());
        assertTrue(mismatch.slots().isEmpty());
        assertNull(mismatch.slotFor(0));
        assertNull(mismatch.slotFor(stale.index));

        lookup.put(7, stale);
        base.get(8).index = 7;
        SophisticatedCraftingSlots.Resolution duplicate = resolve(ADAPTER, menu(crafting(44, 30), 60));
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, duplicate.status());
        assertNull(duplicate.slotFor(7));
    }

    @Test
    void coveredMenusHashCoverageState() {
        StringBuilder fingerprint = new StringBuilder("base");
        InventoryService.appendFingerprintCoverage(fingerprint,
                new InventorySnapshot.SlotCoverage("sophisticated_crafting", "exposed", "open", 10));
        assertEquals("base\ncoverage|sophisticated_crafting|exposed|10", fingerprint.toString());
    }

    @Test
    void absentOrIncompatibleApiIsUnavailable() {
        base(40);
        SophisticatedCraftingSlots old = new SophisticatedCraftingSlots(FakeOldStorageMenu.class.getName(),
                FakeOldMenuBase.class.getName(), FakeRoot.class, FakeCrafting.class.getName());
        SophisticatedCraftingSlots.Resolution missing = resolve(old, new FakeOldStorageMenu());
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, missing.status());
        assertTrue(missing.reason().contains("getOpenContainer"));

        SophisticatedCraftingSlots.Resolution unknownHierarchy = resolve(ADAPTER, new FakeOtherMenu());
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, unknownHierarchy.status());
        assertTrue(unknownHierarchy.slots().isEmpty());
    }

    @Test
    void rejectsDuplicateOutOfRangeAndMismatchedSlots() {
        base(40);

        FakeCrafting duplicate = crafting(44, 30);
        duplicate.slots.set(9, duplicate.slots.get(8));
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, resolve(ADAPTER, menu(duplicate, 60)).status());

        FakeCrafting duplicateId = crafting(44, 30);
        duplicateId.slots.get(9).index = 52;
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, resolve(ADAPTER, menu(duplicateId, 60)).status());

        FakeCrafting baseId = crafting(44, 30);
        baseId.slots.get(0).index = 5;
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, resolve(ADAPTER, menu(baseId, 60)).status());

        FakeCrafting baseIdentity = crafting(44, 30);
        baseIdentity.slots.set(0, base.get(3));
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, resolve(ADAPTER, menu(baseIdentity, 60)).status());

        FakeCrafting beyondTotal = crafting(44, 30);
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, resolve(ADAPTER, menu(beyondTotal, 50)).status());

        FakeCrafting mismatched = crafting(44, 30);
        lookup.put(47, slot(47, 30));
        SophisticatedCraftingSlots.Resolution mismatch = resolve(ADAPTER, menu(mismatched, 60));
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, mismatch.status());
        assertNull(mismatch.slotFor(44));

        FakeCrafting shortTab = crafting(44, 30);
        shortTab.slots.remove(9);
        assertEquals(SophisticatedCraftingSlots.UNAVAILABLE, resolve(ADAPTER, menu(shortTab, 60)).status());
    }
}
