package com.hoyin1600p.cma.edition.recipe;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeManager;


import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class RecipeService {
    private RecipeService() { }

    public static String source(Minecraft minecraft) {
        return minecraft.getSingleplayerServer() == null ? "client_recipe_book" : "minecraft_recipe_manager";
    }

    private static void requireWorld(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("A playable world is required for recipes");
        }
    }

    public static List<Candidate> recipes(Minecraft minecraft) {
        requireWorld(minecraft);
        RecipeManager manager = minecraft.getSingleplayerServer() == null ? minecraft.level.getRecipeManager()
                : minecraft.getSingleplayerServer().getRecipeManager();
        List<Recipe<?>> recipes = new ArrayList<>(manager.getRecipes());
        recipes.sort(Comparator.comparing(recipe -> recipe.getId().toString()));
        List<Candidate> result = new ArrayList<>();
        for (int index = 0; index < recipes.size(); index++) {
            Recipe<?> recipe = recipes.get(index);
            boolean known = minecraft.player.getRecipeBook().contains(recipe);
            if (minecraft.getSingleplayerServer() == null && !known) continue;
            ItemStack output = recipe.getResultItem();
            if (output.isEmpty()) continue;
            List<List<String>> ingredients = new ArrayList<>();
            for (var ingredient : recipe.getIngredients()) {
                if (ingredient.isEmpty()) continue;
                ingredients.add(java.util.Arrays.stream(ingredient.getItems()).filter(stack -> !stack.isEmpty())
                        .map(stack -> Registry.ITEM.getKey(stack.getItem()).toString()).distinct().sorted().toList());
            }
            result.add(new Candidate(recipe.getId().toString(), known ? index : null, recipe, output.copy(), List.copyOf(ingredients), known, !recipe.isSpecial()));
        }
        return List.copyOf(result);
    }
    public static Map<String, Object> search(Minecraft minecraft, String query, int limit) {
        String normalized = query.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> matches = recipes(minecraft).stream()
                .filter(recipe -> recipe.id.toLowerCase(Locale.ROOT).contains(normalized)
                        || recipe.item().toLowerCase(Locale.ROOT).contains(normalized)
                        || recipe.output.getHoverName().getString().toLowerCase(Locale.ROOT).contains(normalized))
                .sorted(Comparator.comparing(Candidate::id).thenComparing(Candidate::item))
                .limit(limit).map(recipe -> describe(minecraft, recipe, 1)).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("query", query);
        result.put("count", matches.size());
        result.put("recipes", matches);
        result.put("source", source(minecraft));
        result.put("jeiEquivalent", false);
        result.put("limitations", limitations(minecraft));
        return result;
    }

    public static Candidate select(Minecraft minecraft, String item, String recipeId) {
        requireWorld(minecraft);
        return recipes(minecraft).stream().filter(recipe -> recipe.crafting() && recipe.item().equals(item))
                .filter(recipe -> recipeId.isBlank() || recipe.id.equals(recipeId))
                .sorted(Comparator.comparingInt((Candidate recipe) -> score(minecraft, recipe)).reversed()
                        .thenComparing(Candidate::id)
                        )
                .findFirst().orElseThrow(() -> new IllegalArgumentException("No displayable crafting recipe produces " + item
                        + (recipeId.isBlank() ? "" : " with exact recipeId " + recipeId) + " in " + source(minecraft)));
    }

    private static int score(Minecraft minecraft, Candidate recipe) {
        int score = recipe.known ? 100 : 0;
        if (minecraft.player.containerMenu instanceof RecipeBookMenu<?> menu
                && recipe.fits(menu.getGridWidth(), menu.getGridHeight())) score += 50;
        if (Boolean.TRUE.equals(RecipePlanner.requirements(recipe.ingredients, itemCounts(minecraft), 1)
                .get("craftableFromInventory"))) score += 25;
        if (recipe.id.startsWith("minecraft:")) score++;
        return score;
    }

    public static Map<String, Object> plan(Minecraft minecraft, String item, int count, String recipeId) {
        return plan(minecraft, select(minecraft, item, recipeId), count);
    }

    public static Map<String, Object> plan(Minecraft minecraft, Candidate recipe, int count) {
        if (!recipe.fixedOutput) {
            throw new IllegalStateException("This recipe has variable display outputs; an exact vanilla craft plan is unavailable");
        }
        int crafts = RecipePlanner.crafts(count, recipe.output.getCount());
        Map<String, Object> result = describe(minecraft, recipe, crafts);
        result.put("requestedCount", count);
        result.put("crafts", crafts);
        result.putAll(RecipePlanner.requirements(recipe.ingredients, itemCounts(minecraft), crafts));
        result.put("recipeKnown", recipe.known);
        return result;
    }

    private static Map<String, Object> describe(Minecraft minecraft, Candidate recipe, int crafts) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recipeId", recipe.id);
        data.put("recipeIdAvailable", recipe.holder != null);
        if (recipe.displayId != null) data.put("displayId", recipe.displayId);
        data.put("recipeClass", recipe.holder == null ? "unknown" : recipe.holder.getClass().getName());
        data.put("serializer", recipe.holder == null ? "unknown"
                : Registry.RECIPE_SERIALIZER.getKey(recipe.holder.getSerializer()).toString());
        data.put("type", recipe.holder == null ? (recipe.crafting() ? "minecraft:crafting" : "unknown")
                : Registry.RECIPE_TYPE.getKey(recipe.holder.getType()).toString());
        data.put("resultItem", recipe.item());
        data.put("resultName", recipe.output.getHoverName().getString());
        data.put("resultPerCraft", recipe.output.getCount());
        data.put("totalResult", (long) recipe.output.getCount() * crafts);
        data.put("fits2x2", recipe.fits(2, 2));
        data.put("fits3x3", recipe.fits(3, 3));
        data.put("special", recipe.holder == null ? null : recipe.holder.isSpecial());
        data.put("ingredients", recipe.ingredients);
        data.put("source", source(minecraft));
        data.put("limitations", limitations(minecraft));
        return data;
    }

    private static List<String> limitations(Minecraft minecraft) {
        return List.of("Ingredient planning counts item IDs; NBT requirements and remainder behavior are verified by the server during crafting.",
                "displayId is an edition-local recipe-list index; exact recipeId is available on 1.19.2 servers.");
    }

    public static Map<String, Integer> itemCounts(Minecraft minecraft) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (minecraft.player == null) return counts;
        var inventory = minecraft.player.getInventory();
        for (int slot = 0; slot < Math.min(36, inventory.getContainerSize()); slot++) addCount(counts, inventory.getItem(slot));
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
                EquipmentSlot.FEET, EquipmentSlot.OFFHAND}) addCount(counts, minecraft.player.getItemBySlot(slot));
        return counts;
    }

    private static void addCount(Map<String, Integer> counts, ItemStack stack) {
        if (!stack.isEmpty()) counts.merge(Registry.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
    }

    public record Candidate(String id, Integer displayId, Recipe<?> holder, ItemStack output,
                            List<List<String>> ingredients, boolean known, boolean fixedOutput) {
        public String item() { return Registry.ITEM.getKey(output.getItem()).toString(); }
        public boolean crafting() { return holder instanceof CraftingRecipe; }
        public boolean fits(int width, int height) { return crafting() && holder.canCraftInDimensions(width, height); }
    }
}