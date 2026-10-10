package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.recipe.RecipeService;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.inventory.ClickType;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/** Vanilla recipe search, planning and crafting. Tier-1 parity with the Forge line; registered from {@link ActionCatalog#standard()}. */
public final class RecipeActions {
    private RecipeActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("recipe.search", "recipe", true, "Search vanilla recipes available to this client.", arguments ->
                SimpleAction.immediate("recipe.search", "Search recipes", context ->
                        ActionOutcome.success("Searched loaded recipes", RecipeService.search(context.minecraft(),
                                arguments.string("query"), arguments.integer("limit")))),
                required("query", "string", "Item ID or name fragment."),
                optional("limit", "integer", 64, "Maximum recipes.").range(1, 512));
        builder.add("recipe.plan", "recipe", true, "Resolve recipe ingredients and inventory availability.", arguments ->
                SimpleAction.immediate("recipe.plan", "Plan crafting", context ->
                        ActionOutcome.success("Planned crafting recipe", RecipeService.plan(context.minecraft(),
                                arguments.string("item"), arguments.integer("count"), arguments.string("recipeId")))),
                required("item", "string", "Output item registry ID."),
                optional("count", "integer", 1, "Requested output count.").atLeast(1),
                optional("recipeId", "string", "", "Exact recipe ID when output is ambiguous."));
        builder.add("recipe.craft", "recipe", false, "Craft through the open synchronized crafting menu.", arguments ->
                        craft(arguments.string("item"), arguments.integer("count"), arguments.string("recipeId")),
                required("item", "string", "Output item registry ID."),
                optional("count", "integer", 1, "Requested output count.").atLeast(1),
                optional("recipeId", "string", "", "Exact recipe ID when output is ambiguous."));
    }

    private static SimpleAction craft(String item, int count, String recipeId) {
        if (count > 4096) throw new IllegalArgumentException("Craft count must be between 1 and 4096");
        return new SimpleAction("recipe.craft", "Craft at least " + count + " " + item, context -> {
            var minecraft = context.minecraft();
            Describe.requirePlayer(minecraft);
            if (minecraft.gameMode == null || !(minecraft.player.containerMenu instanceof RecipeBookMenu<?, ?> menu)) {
                throw new IllegalStateException("Open the player inventory or a crafting table before crafting");
            }
            var recipe = RecipeService.select(minecraft, item, recipeId);
            if (!recipe.fits(menu.getGridWidth(), menu.getGridHeight())) {
                throw new IllegalStateException("Recipe does not fit the current crafting grid");
            }
            if (!recipe.known() || recipe.holder() == null) {
                throw new IllegalStateException("Recipe is not unlocked for the player: " + recipe.id());
            }
            var plan = RecipeService.plan(minecraft, recipe, count);
            int needed = ((Number) plan.get("crafts")).intValue();
            int before = RecipeService.itemCounts(minecraft).getOrDefault(item, 0);
            return new ActionRun() {
                private int requested;
                private int phase;
                private int waitTicks;

                @Override
                public ActionOutcome tick(ActionContext currentContext) {
                    var current = currentContext.minecraft();
                    if (current.player == null || current.level == null || current.gameMode == null
                            || current.player.containerMenu != menu) {
                        return ActionOutcome.failure("Crafting menu changed during recipe execution");
                    }
                    int now = RecipeService.itemCounts(current).getOrDefault(item, 0);
                    if (now - before >= count) {
                        var data = RecipeService.plan(current, recipe, count);
                        data.put("before", before);
                        data.put("after", now);
                        data.put("craftedDelta", now - before);
                        data.put("craftsRequested", requested);
                        return ActionOutcome.success("Crafted requested item", data);
                    }
                    if (requested >= needed && phase == 0) {
                        return ActionOutcome.failure("Recipe requests completed without producing the requested count");
                    }
                    if (phase == 0) {
                        current.gameMode.handlePlaceRecipe(menu.containerId, recipe.holder(), false);
                        requested++;
                        waitTicks = 0;
                        phase = 1;
                    } else if (phase == 1) {
                        var output = menu.getSlot(menu.getResultSlotIndex()).getItem();
                        if (!output.isEmpty() && item.equals(BuiltInRegistries.ITEM.getKey(output.getItem()).toString())) {
                            current.gameMode.handleInventoryMouseClick(menu.containerId, menu.getSlot(menu.getResultSlotIndex()).index, 0,
                                    ClickType.QUICK_MOVE, current.player);
                            waitTicks = 0;
                            phase = 2;
                        } else if (++waitTicks > 20) {
                            return ActionOutcome.failure("Server did not populate the crafting result; ingredients may be missing");
                        }
                    } else if (++waitTicks >= 2) {
                        phase = 0;
                    }
                    return null;
                }
            };
        });
    }
}
