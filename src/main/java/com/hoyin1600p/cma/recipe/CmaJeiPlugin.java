package com.hoyin1600p.cma.recipe;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Uses the public JEI 9.7 lookup API, not Minecraft's RecipeManager or JEI internals. */
@JeiPlugin
public final class CmaJeiPlugin implements IModPlugin {
    @Override public ResourceLocation getPluginUid() { return ResourceLocation.parse("cma:runtime_control"); }

    // Newer JEI calls this optional lifecycle callback; harmless on JEI 9.7.
    public void onRuntimeUnavailable() { JeiActions.install(null); }

    @Override public void onRuntimeAvailable(IJeiRuntime runtime) {
        JeiActions.install((operation, category, item, role, filter, offset, limit, includeHidden) -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level == null || minecraft.player == null) {
                if (operation.equals("status")) return Map.of("available", false, "reason", "no_world");
                throw new IllegalStateException("A loaded world is required for JEI runtime access");
            }
            if (operation.equals("status")) return Map.of("available", true, "source", "jei_runtime",
                    "filterText", runtime.getIngredientFilter().getFilterText());
            if (operation.equals("filter")) {
                runtime.getIngredientFilter().setFilterText(filter);
                return Map.of("filterText", runtime.getIngredientFilter().getFilterText());
            }
            List<IFocus<?>> focuses = new ArrayList<>();
            if (!item.isBlank()) {
                ResourceLocation id = ResourceLocation.parse(item);
                if (!ForgeRegistries.ITEMS.containsKey(id)) throw new IllegalArgumentException("Unknown item: " + item);
                focuses.add(runtime.getJeiHelpers().getFocusFactory().createFocus(
                        switch (role) {
                            case "input" -> RecipeIngredientRole.INPUT;
                            case "catalyst" -> RecipeIngredientRole.CATALYST;
                            default -> RecipeIngredientRole.OUTPUT;
                        }, VanillaTypes.ITEM_STACK, new ItemStack(ForgeRegistries.ITEMS.getValue(id))));
            }
            var lookup = runtime.getRecipeManager().createRecipeCategoryLookup().limitFocus(focuses);
            if (operation.equals("categories")) {
                if (includeHidden) lookup.includeHidden();
                var page = lookup.get().skip(offset).limit(limit + 1L).toList();
                var visible = runtime.getRecipeManager().createRecipeCategoryLookup().limitFocus(focuses).get()
                        .filter(page::contains).limit(page.size()).toList();
                return Map.of("source", "jei_runtime", "offset", offset, "hasMore", page.size() > limit,
                        "categories", page.stream().limit(limit).map(value -> Map.of(
                                "categoryId", value.getRecipeType().getUid().toString(),
                                "title", value.getTitle().getString(), "visible", visible.contains(value))).toList());
            }
            IRecipeCategory<?> selected = null;
            if (!category.isBlank()) {
                var categoryLookup = runtime.getRecipeManager().createRecipeCategoryLookup();
                if (includeHidden && operation.equals("recipes")) categoryLookup.includeHidden();
                selected = categoryLookup.get()
                        .filter(value -> value.getRecipeType().getUid().toString().equals(category))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("No visible JEI category: " + category));
            }
            if (operation.equals("show")) {
                if (selected != null && !focuses.isEmpty()) {
                    throw new IllegalArgumentException("Specify either a category or an item focus for jei.show, not both");
                }
                if (selected != null) runtime.getRecipesGui().showTypes(List.of(selected.getRecipeType()));
                else if (!focuses.isEmpty()) runtime.getRecipesGui().show(focuses);
                else throw new IllegalArgumentException("jei.show needs category or item");
                return Map.of("opened", true, "screen", minecraft.screen == null ? "none" : minecraft.screen.getClass().getName());
            }
            if (!operation.equals("recipes")) throw new IllegalArgumentException("Unknown JEI operation");
            if (selected == null) throw new IllegalArgumentException("jei.recipes requires an exact category ID");
            return recipes(runtime, selected, focuses, offset, limit, includeHidden);
        });
    }

    private static <T> Map<String, Object> recipes(IJeiRuntime runtime, IRecipeCategory<T> category,
                                                  List<IFocus<?>> focuses, int offset, int limit, boolean includeHidden) {
        var lookup = runtime.getRecipeManager().createRecipeLookup(category.getRecipeType()).limitFocus(focuses);
        if (includeHidden) lookup.includeHidden();
        var page = lookup.get().skip(offset).limit(limit + 1L).toList();
        boolean categoryVisible = runtime.getRecipeManager().createRecipeCategoryLookup().get()
                .anyMatch(value -> value.getRecipeType().equals(category.getRecipeType()));
        var visible = runtime.getRecipeManager().createRecipeLookup(category.getRecipeType()).limitFocus(focuses)
                .get().filter(page::contains).limit(page.size()).toList();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (T recipe : page.stream().limit(limit).toList()) {
            Map<String, Object> row = new LinkedHashMap<>();
            ResourceLocation id = category.getRegistryName(recipe);
            row.put("recipeId", id == null ? "" : id.toString());
            row.put("registryNameAvailable", id != null);
            row.put("recipeClass", recipe.getClass().getName());
            row.put("visible", categoryVisible && visible.contains(recipe));
            // Custom JEI recipes may not have vanilla IDs or ingredients; never invent them.
            if (recipe instanceof Recipe<?> vanilla) {
                row.put("minecraftRecipe", RecipeService.describe(Minecraft.getInstance(), vanilla, 1));
            }
            rows.add(row);
        }
        return Map.of("source", "jei_runtime", "categoryId", category.getRecipeType().getUid().toString(),
                "offset", offset, "hasMore", page.size() > limit, "recipes", rows,
                "hiddenRecipesIncluded", includeHidden, "categoryVisible", categoryVisible);
    }
}
