package com.hoyin1600p.cma.edition.recipe;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RecipePlannerTest {
    @Test
    void roundsUpWithoutOverflow() {
        assertEquals(2, RecipePlanner.crafts(5, 4));
        assertEquals(536870912, RecipePlanner.crafts(Integer.MAX_VALUE, 4));
        assertThrows(IllegalArgumentException.class, () -> RecipePlanner.crafts(0, 4));
    }

    @Test
    void cannotSpendSameInventoryAcrossRepeatedSlots() {
        Map<String, Integer> inventory = Map.of("minecraft:oak_planks", 3);
        var plan = RecipePlanner.requirements(List.of(List.of("minecraft:oak_planks"), List.of("minecraft:oak_planks")), inventory, 2);
        assertEquals(false, plan.get("craftableFromInventory"));
        var requirements = (List<?>) plan.get("requirements");
        assertEquals(3, ((Map<?, ?>) requirements.get(0)).get("available"));
        assertEquals(1, ((Map<?, ?>) requirements.get(1)).get("available"));
        assertEquals(3, inventory.get("minecraft:oak_planks"));
    }

    @Test
    void picksAvailableAlternativeAndRejectsUnresolvedSlot() {
        var inventory = Map.of("minecraft:oak_planks", 2, "minecraft:birch_planks", 4);
        var plan = RecipePlanner.requirements(List.of(List.of("minecraft:oak_planks", "minecraft:birch_planks")), inventory, 3);
        assertEquals(true, plan.get("craftableFromInventory"));
        assertEquals(false, RecipePlanner.requirements(List.of(List.of()), inventory, 1).get("craftableFromInventory"));
    }
}
