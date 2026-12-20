package com.hoyin1600p.cma.edition.recipe;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 1.20.4 synchronizes RecipeHolder values and exact resource IDs, with a one-parameter RecipeBookMenu. */
public final class RecipeService {
    private RecipeService() { }

    public static String source(Minecraft minecraft) {
        return minecraft.getSingleplayerServer() == null ? "client_recipe_book" : "minecraft_recipe_manager";
    }

    private static void requireWorld(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || minecraft.getConnection() == null) {
            throw new IllegalStateException("A playable world is required for recipes");
        }
    }

    public static List<Candidate> recipes(Minecraft minecraft) {
        requireWorld(minecraft);
        var server = minecraft.getSingleplayerServer();
        var manager = server == null ? minecraft.getConnection().getRecipeManager() : server.getRecipeManager();
        List<Candidate> result = new ArrayList<>();
        for (RecipeHolder<?> holder : manager.getRecipes()) {
            boolean known = minecraft.player.getRecipeBook().contains(holder);
            if (server == null && !known) continue;
            ItemStack output = holder.value().getResultItem(minecraft.level.registryAccess());
            if (output.isEmpty()) continue;
            List<List<String>> ingredients = new ArrayList<>();
            for (var ingredient : holder.value().getIngredients()) {
                if (ingredient.isEmpty()) continue;
                ingredients.add(Arrays.stream(ingredient.getItems()).filter(stack -> !stack.isEmpty())
                        .map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()).distinct().sorted().toList());
            }
            result.add(new Candidate(holder.id().toString(), holder, output.copy(), List.copyOf(ingredients),
                    known, !holder.value().isSpecial()));
        }
        return result;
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
        result.put("query", query); result.put("count", matches.size()); result.put("recipes", matches);
        result.put("source", source(minecraft)); result.put("jeiEquivalent", false);
        result.put("limitations", limitations());
        return result;
    }

    public static Candidate select(Minecraft minecraft, String item, String recipeId) {
        return recipes(minecraft).stream().filter(recipe -> recipe.crafting() && recipe.item().equals(item))
                .filter(recipe -> recipeId.isBlank() || recipe.id.equals(recipeId))
                .sorted(Comparator.comparingInt((Candidate recipe) -> score(minecraft, recipe)).reversed()
                        .thenComparing(Candidate::id))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("No static crafting recipe produces " + item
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
        if (!recipe.fixedOutput) throw new IllegalStateException("An exact static craft plan is unavailable for this special recipe");
        int crafts = RecipePlanner.crafts(count, recipe.output.getCount());
        Map<String, Object> result = describe(minecraft, recipe, crafts);
        result.put("requestedCount", count); result.put("crafts", crafts);
        result.putAll(RecipePlanner.requirements(recipe.ingredients, itemCounts(minecraft), crafts));
        result.put("recipeKnown", recipe.known);
        return result;
    }

    private static Map<String, Object> describe(Minecraft minecraft, Candidate recipe, int crafts) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recipeId", recipe.id); data.put("recipeIdAvailable", true);
        data.put("recipeClass", recipe.holder.value().getClass().getName());
        data.put("serializer", BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.holder.value().getSerializer()).toString());
        data.put("type", BuiltInRegistries.RECIPE_TYPE.getKey(recipe.holder.value().getType()).toString());
        data.put("resultItem", recipe.item()); data.put("resultName", recipe.output.getHoverName().getString());
        data.put("resultPerCraft", recipe.output.getCount()); data.put("totalResult", (long) recipe.output.getCount() * crafts);
        data.put("fits2x2", recipe.fits(2, 2)); data.put("fits3x3", recipe.fits(3, 3));
        data.put("special", recipe.holder.value().isSpecial()); data.put("ingredients", recipe.ingredients);
        data.put("source", source(minecraft)); data.put("limitations", limitations());
        return data;
    }

    private static List<String> limitations() {
        return List.of("Recipes without static outputs cannot be searched or planned; special recipes cannot be planned exactly.",
                "Ingredient planning counts item IDs; NBT requirements and remainder behavior are verified by the server during crafting.");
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
        if (!stack.isEmpty()) counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
    }

    public record Candidate(String id, RecipeHolder<?> holder, ItemStack output, List<List<String>> ingredients,
                            boolean known, boolean fixedOutput) {
        public String item() { return BuiltInRegistries.ITEM.getKey(output.getItem()).toString(); }
        public boolean crafting() { return holder.value() instanceof CraftingRecipe; }
        public boolean fits(int width, int height) { return crafting() && holder.value().canCraftInDimensions(width, height); }
    }
}
