package com.hoyin1600p.cma.edition.recipe;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.AbstractCraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.display.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 1.21.2+ synchronizes RecipeDisplayEntry values on the client and RecipeHolder on the server. */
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
        List<RecipeDisplayEntry> known = new ArrayList<>();
        Set<RecipeDisplayId> knownIds = new HashSet<>();
        for (var collection : minecraft.player.getRecipeBook().getCollections()) {
            for (var entry : collection.getRecipes()) {
                if (knownIds.add(entry.id())) {
                    known.add(entry);
                }
            }
        }
        List<Candidate> result = new ArrayList<>();
        var server = minecraft.getSingleplayerServer();
        if (server == null) {
            for (var entry : known) {
                add(minecraft, result, "", entry.display(), entry.id(), null, true);
            }
        } else {
            RecipeManager manager = server.getRecipeManager();
            for (RecipeHolder<?> holder : manager.getRecipes()) {
                List<RecipeDisplayEntry> entries = new ArrayList<>();
                manager.listDisplaysForRecipe(holder.id(), entries::add);
                if (!entries.isEmpty()) {
                    for (RecipeDisplayEntry entry : entries) {
                        boolean unlocked = knownIds.contains(entry.id());
                        add(minecraft, result, holder.id().location().toString(), entry.display(),
                                unlocked ? entry.id() : null, holder, unlocked);
                    }
                } else {
                    for (RecipeDisplay display : holder.value().display()) {
                        add(minecraft, result, holder.id().location().toString(), display, null, holder, false);
                    }
                }
            }
        }
        return result;
    }

    private static void add(Minecraft minecraft, List<Candidate> result, String id, RecipeDisplay display,
                            RecipeDisplayId displayId, RecipeHolder<?> holder, boolean known) {
        var context = SlotDisplayContext.fromLevel(minecraft.level);
        List<SlotDisplay> slots = ingredientSlots(display);
        List<List<String>> ingredients = new ArrayList<>();
        for (SlotDisplay slot : slots) {
            if (slot instanceof SlotDisplay.Empty) {
                continue;
            }
            ingredients.add(slot.resolveForStacks(context).stream().filter(stack -> !stack.isEmpty())
                    .map(stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()).distinct().sorted().toList());
        }
        List<ItemStack> outputs = display.result().resolveForStacks(context).stream()
                .filter(stack -> !stack.isEmpty()).toList();
        for (ItemStack output : outputs) {
            result.add(new Candidate(id, displayId, display, holder, output.copy(), List.copyOf(ingredients),
                    known, outputs.size() == 1));
        }
    }

    private static List<SlotDisplay> ingredientSlots(RecipeDisplay display) {
        if (display instanceof ShapedCraftingRecipeDisplay shaped) return shaped.ingredients();
        if (display instanceof ShapelessCraftingRecipeDisplay shapeless) return shapeless.ingredients();
        if (display instanceof FurnaceRecipeDisplay furnace) return List.of(furnace.ingredient());
        if (display instanceof StonecutterRecipeDisplay stonecutter) return List.of(stonecutter.input());
        if (display instanceof SmithingRecipeDisplay smithing) return List.of(smithing.template(), smithing.base(), smithing.addition());
        return List.of();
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
        if (!recipeId.isBlank() && minecraft.getSingleplayerServer() == null) {
            throw new IllegalArgumentException("Exact recipeId cannot be verified from client_recipe_book: "
                    + "multiplayer sends display IDs without server recipe resource IDs; refusing a replacement recipe");
        }
        return recipes(minecraft).stream().filter(recipe -> recipe.crafting() && recipe.item().equals(item))
                .filter(recipe -> recipeId.isBlank() || recipe.id.equals(recipeId))
                .sorted(Comparator.comparingInt((Candidate recipe) -> score(minecraft, recipe)).reversed()
                        .thenComparing(Candidate::id)
                        .thenComparingInt(recipe -> recipe.displayId == null ? Integer.MAX_VALUE : recipe.displayId.index()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("No displayable crafting recipe produces " + item
                        + (recipeId.isBlank() ? "" : " with exact recipeId " + recipeId) + " in " + source(minecraft)));
    }

    private static int score(Minecraft minecraft, Candidate recipe) {
        int score = recipe.known ? 100 : 0;
        if (minecraft.player.containerMenu instanceof AbstractCraftingMenu menu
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
        if (recipe.displayId != null) data.put("displayId", recipe.displayId.index());
        data.put("recipeClass", recipe.holder == null ? recipe.display.getClass().getName() : recipe.holder.value().getClass().getName());
        data.put("serializer", recipe.holder == null ? "unknown"
                : BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.holder.value().getSerializer()).toString());
        data.put("type", recipe.holder == null ? (recipe.crafting() ? "minecraft:crafting" : "unknown")
                : BuiltInRegistries.RECIPE_TYPE.getKey(recipe.holder.value().getType()).toString());
        data.put("resultItem", recipe.item());
        data.put("resultName", recipe.output.getHoverName().getString());
        data.put("resultPerCraft", recipe.output.getCount());
        data.put("totalResult", (long) recipe.output.getCount() * crafts);
        data.put("fits2x2", recipe.fits(2, 2));
        data.put("fits3x3", recipe.fits(3, 3));
        data.put("special", recipe.holder == null ? null : recipe.holder.value().isSpecial());
        data.put("ingredients", recipe.ingredients);
        data.put("source", source(minecraft));
        data.put("limitations", limitations(minecraft));
        return data;
    }

    private static List<String> limitations(Minecraft minecraft) {
        return minecraft.getSingleplayerServer() == null
                ? List.of("Only unlocked client recipe displays are available; server recipe IDs, serializers and special flags are unavailable.",
                          "Ingredient planning counts item IDs; component requirements and remainder behavior are verified by the server during crafting.")
                : List.of("Recipes without static display outputs cannot be searched or planned.",
                          "Ingredient planning counts item IDs; component requirements and remainder behavior are verified by the server during crafting.");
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

    public record Candidate(String id, RecipeDisplayId displayId, RecipeDisplay display, RecipeHolder<?> holder,
                            ItemStack output, List<List<String>> ingredients, boolean known, boolean fixedOutput) {
        public String item() { return BuiltInRegistries.ITEM.getKey(output.getItem()).toString(); }
        public boolean crafting() { return display instanceof ShapedCraftingRecipeDisplay || display instanceof ShapelessCraftingRecipeDisplay; }
        public boolean fits(int width, int height) {
            if (display instanceof ShapedCraftingRecipeDisplay shaped) return shaped.width() <= width && shaped.height() <= height;
            if (display instanceof ShapelessCraftingRecipeDisplay shapeless) return shapeless.ingredients().size() <= width * height;
            return false;
        }
    }
}
