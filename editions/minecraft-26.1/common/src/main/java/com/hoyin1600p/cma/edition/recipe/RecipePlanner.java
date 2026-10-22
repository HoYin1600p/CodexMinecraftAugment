package com.hoyin1600p.cma.edition.recipe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Inventory accounting for repeated ingredient slots; never spends one stack twice. */
public final class RecipePlanner {
    private RecipePlanner() { }

    public static int crafts(int requested, int perCraft) {
        if (requested < 1 || perCraft < 1) {
            throw new IllegalArgumentException("Recipe counts must be positive");
        }
        return (int) (((long) requested + perCraft - 1) / perCraft);
    }

    public static Map<String, Object> requirements(List<List<String>> ingredients, Map<String, Integer> inventory, int crafts) {
        Map<String, Integer> remaining = new LinkedHashMap<>(inventory);
        List<Map<String, Object>> requirements = new ArrayList<>();
        boolean craftable = true;
        for (List<String> options : ingredients) {
            String selected = "";
            int have = 0;
            for (String option : options) {
                int count = remaining.getOrDefault(option, 0);
                if (selected.isEmpty() || count > have) {
                    selected = option;
                    have = count;
                }
            }
            boolean satisfied = !selected.isEmpty() && have >= crafts;
            craftable &= satisfied;
            if (!selected.isEmpty()) {
                remaining.put(selected, Math.max(0, have - crafts));
            }
            requirements.add(Map.of("options", options, "selected", selected, "needed", crafts,
                    "available", have, "satisfied", satisfied));
        }
        return Map.of("requirements", requirements, "craftableFromInventory", craftable);
    }
}
