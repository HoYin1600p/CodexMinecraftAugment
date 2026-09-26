package com.hoyin1600p.cma.plan;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlanVerifierTest {
    record Slot(int index, String item) {
    }

    record Snapshot(int menuId, String menuClass, List<Slot> slots) {
    }

    private static final Map<String, Object> RESULT = Map.of(
            "inventory", new Snapshot(7, "net.minecraft.world.inventory.ChestMenu",
                    List.of(new Slot(0, "minecraft:stone"), new Slot(1, "minecraft:dirt"))),
            "plain", Map.of("count", 3),
            "names", List.of("a", "b"));

    @Test
    void traversesNestedMaps() {
        assertEquals(3, PlanVerifier.valueAt(RESULT, "plain.count"));
    }

    @Test
    void traversesRecordFields() {
        assertEquals(7, ((Number) PlanVerifier.valueAt(RESULT, "inventory.menuId")).intValue());
        assertEquals("net.minecraft.world.inventory.ChestMenu", PlanVerifier.valueAt(RESULT, "inventory.menuClass"));
    }

    @Test
    void traversesListIndexes() {
        assertEquals("minecraft:dirt", PlanVerifier.valueAt(RESULT, "inventory.slots.1.item"));
        assertEquals("b", PlanVerifier.valueAt(RESULT, "names.1"));
    }

    @Test
    void returnsNullForMissingPaths() {
        assertNull(PlanVerifier.valueAt(RESULT, "inventory.missing"));
        assertNull(PlanVerifier.valueAt(RESULT, "inventory.slots.9.item"));
        assertNull(PlanVerifier.valueAt(RESULT, "plain.count.deeper"));
    }
}
