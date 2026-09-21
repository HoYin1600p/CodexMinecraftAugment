package com.hoyin1600p.cma.recipe;

import com.hoyin1600p.cma.inventory.InventoryService;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class RecipeService {
    private RecipeService() {
    }

    public static List<Map<String, Object>> search(Minecraft minecraft, String query, int limit) {
        requireWorld(minecraft);
        String normalized = query == null ? "" : query.toLowerCase(Locale.ROOT);
        List<Recipe<?>> matches = minecraft.level.getRecipeManager().getRecipes().stream()
                .filter(recipe -> matches(recipe, normalized))
                .sorted(Comparator.comparing(recipe -> recipe.getId().toString()))
                .limit(limit)
                .toList();
        return matches.stream().map(recipe -> describe(minecraft, recipe, 1)).toList();
    }

    public static CraftingRecipe findCraftingRecipe(Minecraft minecraft, String itemId, String recipeId) {
        requireWorld(minecraft);
        ResourceLocation requestedItem = ResourceLocation.parse(itemId);
        ResourceLocation requestedRecipe = recipeId == null || recipeId.isBlank()
                ? null
                : ResourceLocation.parse(recipeId);
        List<CraftingRecipe> matches = minecraft.level.getRecipeManager()
                .getAllRecipesFor(RecipeType.CRAFTING).stream()
                .filter(recipe -> requestedItem.equals(ForgeRegistries.ITEMS.getKey(recipe.getResultItem().getItem())))
                .toList();
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("No loaded crafting recipe produces " + itemId);
        }
        if (requestedRecipe != null) {
            Optional<CraftingRecipe> exact = matches.stream()
                    .filter(recipe -> recipe.getId().equals(requestedRecipe))
                    .findFirst();
            if (exact.isPresent()) {
                return exact.get();
            }
            throw new IllegalArgumentException("Requested recipe " + recipeId
                    + " is not loaded or does not produce " + itemId + "; refusing a different recipe");
        }
        int gridWidth = minecraft.player.containerMenu instanceof RecipeBookMenu<?> menu ? menu.getGridWidth() : 0;
        int gridHeight = minecraft.player.containerMenu instanceof RecipeBookMenu<?> menu ? menu.getGridHeight() : 0;
        return matches.stream()
                .sorted(Comparator
                        .comparingInt((CraftingRecipe recipe) -> recipeScore(minecraft, recipe, gridWidth, gridHeight))
                        .reversed()
                        .thenComparing(recipe -> recipe.getId().toString()))
                .findFirst()
                .orElseThrow();
    }

    public static Map<String, Object> plan(Minecraft minecraft, String itemId, int count, String recipeId) {
        CraftingRecipe recipe = findCraftingRecipe(minecraft, itemId, recipeId);
        int resultCount = Math.max(1, recipe.getResultItem().getCount());
        int crafts = (count + resultCount - 1) / resultCount;
        Map<String, Integer> available = new LinkedHashMap<>(InventoryService.playerItemCounts(minecraft));
        List<Map<String, Object>> requirements = new ArrayList<>();
        boolean craftable = true;
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient.isEmpty()) {
                continue;
            }
            List<String> options = itemIds(ingredient);
            String selected = options.stream()
                    .max(Comparator.comparingInt(value -> available.getOrDefault(value, 0)))
                    .orElse("");
            int have = available.getOrDefault(selected, 0);
            int needed = crafts;
            if (have < needed) {
                craftable = false;
            }
            if (!selected.isBlank()) {
                available.put(selected, Math.max(0, have - needed));
            }
            requirements.add(Map.of(
                    "options", options,
                    "selected", selected,
                    "needed", needed,
                    "available", have,
                    "satisfied", have >= needed
            ));
        }
        Map<String, Object> result = new LinkedHashMap<>(describe(minecraft, recipe, crafts));
        result.put("requestedCount", count);
        result.put("crafts", crafts);
        result.put("requirements", requirements);
        result.put("craftableFromInventory", craftable);
        result.put("recipeKnown", minecraft.player.getRecipeBook().contains(recipe));
        if (recipeId != null && !recipeId.isBlank() && !recipe.getId().toString().equals(recipeId)) {
            result.put("requestedRecipeId", recipeId);
            result.put("replacementRecipeSelected", true);
        }
        return result;
    }

    private static int recipeScore(Minecraft minecraft, CraftingRecipe recipe, int gridWidth, int gridHeight) {
        int score = 0;
        if (minecraft.player.getRecipeBook().contains(recipe)) {
            score += 100;
        }
        if (gridWidth > 0 && recipe.canCraftInDimensions(gridWidth, gridHeight)) {
            score += 50;
        }
        if (craftableFromInventory(minecraft, recipe)) {
            score += 25;
        }
        if (recipe.getId().getNamespace().equals("minecraft")) {
            score += 1;
        }
        return score;
    }

    private static boolean craftableFromInventory(Minecraft minecraft, CraftingRecipe recipe) {
        Map<String, Integer> available = new LinkedHashMap<>(InventoryService.playerItemCounts(minecraft));
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient.isEmpty()) {
                continue;
            }
            String selected = itemIds(ingredient).stream()
                    .max(Comparator.comparingInt(value -> available.getOrDefault(value, 0)))
                    .orElse("");
            int count = available.getOrDefault(selected, 0);
            if (count < 1) {
                return false;
            }
            available.put(selected, count - 1);
        }
        return true;
    }

    public static Map<String, Object> describe(Minecraft minecraft, Recipe<?> recipe, int crafts) {
        ItemStack output = recipe.getResultItem();
        ResourceLocation outputId = ForgeRegistries.ITEMS.getKey(output.getItem());
        ResourceLocation serializer = ForgeRegistries.RECIPE_SERIALIZERS.getKey(recipe.getSerializer());
        ResourceLocation type = net.minecraft.core.Registry.RECIPE_TYPE.getKey(recipe.getType());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recipeId", recipe.getId().toString());
        data.put("recipeClass", recipe.getClass().getName());
        data.put("serializer", serializer == null ? "unknown" : serializer.toString());
        data.put("type", type == null ? "unknown" : type.toString());
        data.put("resultItem", outputId == null ? "unknown" : outputId.toString());
        data.put("resultName", output.getHoverName().getString());
        data.put("resultPerCraft", output.getCount());
        data.put("totalResult", output.getCount() * crafts);
        data.put("fits2x2", recipe.canCraftInDimensions(2, 2));
        data.put("fits3x3", recipe.canCraftInDimensions(3, 3));
        data.put("special", recipe.isSpecial());
        data.put("ingredients", recipe.getIngredients().stream()
                .filter(ingredient -> !ingredient.isEmpty())
                .map(RecipeService::itemIds)
                .toList());
        return data;
    }

    private static boolean matches(Recipe<?> recipe, String query) {
        if (query.isBlank()) {
            return true;
        }
        ItemStack result = recipe.getResultItem();
        ResourceLocation item = ForgeRegistries.ITEMS.getKey(result.getItem());
        return recipe.getId().toString().toLowerCase(Locale.ROOT).contains(query)
                || (item != null && item.toString().toLowerCase(Locale.ROOT).contains(query))
                || result.getHoverName().getString().toLowerCase(Locale.ROOT).contains(query);
    }

    private static List<String> itemIds(Ingredient ingredient) {
        List<String> values = new ArrayList<>();
        for (ItemStack stack : ingredient.getItems()) {
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (id != null && !values.contains(id.toString())) {
                values.add(id.toString());
            }
        }
        return List.copyOf(values);
    }

    private static void requireWorld(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("A playable world is required for recipe inspection");
        }
    }
}
