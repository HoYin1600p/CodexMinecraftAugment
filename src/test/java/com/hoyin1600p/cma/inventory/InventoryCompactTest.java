package com.hoyin1600p.cma.inventory;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryCompactTest {
    private static InventorySnapshot.SlotInfo slot(int index, String role, InventorySnapshot.StackInfo stack) {
        return new InventorySnapshot.SlotInfo(index, index, role, "net.minecraft.world.inventory.Slot",
                "net.minecraft.world.entity.player.Inventory", 8, 142, true, true, true, stack);
    }

    @Test
    void keepsOnlyNonEmptySlotsWithGuardFields() {
        InventorySnapshot.StackInfo pick = new InventorySnapshot.StackInfo("minecraft:diamond_pickaxe", 1, 12, 1561, 1,
                "Digger", true, true, true, "{Damage:12}", Map.of("Damage", 12));
        InventorySnapshot snapshot = new InventorySnapshot(true, "none", "net.minecraft.world.inventory.InventoryMenu",
                "none", 0, 7, 0, pick, InventorySnapshot.StackInfo.empty(),
                List.of(slot(36, "hotbar", pick), slot(37, "hotbar", InventorySnapshot.StackInfo.empty()),
                        slot(9, "player_main", InventorySnapshot.StackInfo.empty())),
                "abc123", InventorySnapshot.SlotCoverage.notApplicable());

        Map<String, Object> compact = InventoryService.compact(snapshot);
        assertFalse(compact.containsKey("slotCoverage"));

        assertEquals(0, compact.get("menuId"));
        assertEquals("abc123", compact.get("fingerprint"));
        assertFalse(compact.containsKey("carried"));
        List<?> slots = (List<?>) compact.get("slots");
        assertEquals(1, slots.size());
        Map<?, ?> first = (Map<?, ?>) slots.get(0);
        assertEquals(36, first.get("slot"));
        assertEquals("minecraft:diamond_pickaxe", first.get("item"));
        assertEquals("Digger", first.get("name"));
        assertEquals("{Damage:12}", first.get("nbt"));
        assertFalse(first.containsKey("slotClass"));
        assertEquals(Map.of("hotbar", 1, "player_main", 1), compact.get("emptyByRole"));
        assertTrue(String.valueOf(compact).length() * 2 < String.valueOf(snapshot).length());
    }

    @Test
    void reportsAdapterCoverageWhenApplicable() {
        InventorySnapshot snapshot = new InventorySnapshot(true, "none", "menu", "sophisticatedstorage:chest", 3, 7,
                0, InventorySnapshot.StackInfo.empty(), InventorySnapshot.StackInfo.empty(), List.of(), "abc123",
                new InventorySnapshot.SlotCoverage("sophisticated_crafting", "tab_closed", "hidden", 0));

        Map<?, ?> coverage = (Map<?, ?>) InventoryService.compact(snapshot).get("slotCoverage");

        assertEquals("tab_closed", coverage.get("status"));
        assertEquals(0, coverage.get("extraSlots"));
    }
}
