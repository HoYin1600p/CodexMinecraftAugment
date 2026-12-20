package com.hoyin1600p.cma.recipe;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import com.hoyin1600p.cma.inventory.InventoryService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.RecipeBookMenu;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.LinkedHashMap;
import java.util.Map;

public final class RecipeActions {
    private RecipeActions() {
    }

    public static ControlAction search(String query, int limit) {
        return immediate("recipe.search", "Search loaded recipes for " + query, context -> {
            var recipes = RecipeService.search(context.minecraft(), query, limit);
            return ActionOutcome.success("Searched loaded recipes", Map.of(
                    "query", query,
                    "count", recipes.size(),
                    "recipes", recipes,
                    "source", "minecraft_recipe_manager",
                    "jeiEquivalent", false
            ));
        });
    }

    public static ControlAction plan(String itemId, int count, String recipeId) {
        return immediate("recipe.plan", "Plan crafting " + count + " " + itemId, context ->
                ActionOutcome.success("Planned crafting recipe", RecipeService.plan(
                        context.minecraft(), itemId, count, recipeId)));
    }

    public static ControlAction craft(String itemId, int count, String recipeId) {
        if (count < 1 || count > 4096) {
            throw new IllegalArgumentException("Craft count must be between 1 and 4096");
        }
        return new ControlAction() {
            @Override
            public String type() {
                return "recipe.craft";
            }

            @Override
            public String describe() {
                return "Craft at least " + count + " " + itemId;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                Minecraft minecraft = context.minecraft();
                LocalPlayer player = requirePlayer(minecraft);
                if (minecraft.gameMode == null) {
                    throw new IllegalStateException("No client game mode is available");
                }
                if (!(player.containerMenu instanceof RecipeBookMenu<?> menu)) {
                    throw new IllegalStateException("Open the player inventory or a crafting table before crafting");
                }
                CraftingRecipe recipe = RecipeService.findCraftingRecipe(minecraft, itemId, recipeId);
                if (!recipe.canCraftInDimensions(menu.getGridWidth(), menu.getGridHeight())) {
                    throw new IllegalStateException("Recipe " + recipe.getId() + " does not fit the current "
                            + menu.getGridWidth() + "x" + menu.getGridHeight() + " crafting grid");
                }
                if (!player.getRecipeBook().contains(recipe)) {
                    throw new IllegalStateException("Recipe is not unlocked for the player: " + recipe.getId());
                }
                ResourceLocation requested = ResourceLocation.parse(itemId);
                int before = InventoryService.playerItemCounts(minecraft).getOrDefault(itemId, 0);
                int craftsNeeded = (count + Math.max(1, recipe.getResultItem().getCount()) - 1)
                        / Math.max(1, recipe.getResultItem().getCount());

                return new ActionExecution() {
                    private int craftsRequested;
                    private int phase;
                    private int waitTicks;

                    @Override
                    public ActionOutcome tick(ControlContext tickContext) {
                        Minecraft current = tickContext.minecraft();
                        LocalPlayer currentPlayer = requirePlayer(current);
                        if (current.gameMode == null || currentPlayer.containerMenu != menu) {
                            return ActionOutcome.failure("Crafting menu changed during recipe execution");
                        }
                        int now = InventoryService.playerItemCounts(current).getOrDefault(itemId, 0);
                        if (now - before >= count) {
                            Map<String, Object> data = new LinkedHashMap<>(RecipeService.plan(
                                    current, itemId, count, recipe.getId().toString()));
                            data.put("before", before);
                            data.put("after", now);
                            data.put("craftedDelta", now - before);
                            data.put("craftsRequested", craftsRequested);
                            return ActionOutcome.success("Crafted requested item", data);
                        }
                        if (craftsRequested >= craftsNeeded && phase == 0) {
                            return ActionOutcome.failure("Recipe requests completed without producing the requested count");
                        }

                        if (phase == 0) {
                            current.gameMode.handlePlaceRecipe(menu.containerId, recipe, false);
                            craftsRequested++;
                            waitTicks = 0;
                            phase = 1;
                            return null;
                        }
                        if (phase == 1) {
                            waitTicks++;
                            var output = menu.getSlot(menu.getResultSlotIndex()).getItem();
                            ResourceLocation outputId = ForgeRegistries.ITEMS.getKey(output.getItem());
                            if (!output.isEmpty() && requested.equals(outputId)) {
                                current.gameMode.handleInventoryMouseClick(
                                        menu.containerId,
                                        menu.getResultSlotIndex(),
                                        0,
                                        ClickType.QUICK_MOVE,
                                        currentPlayer
                                );
                                waitTicks = 0;
                                phase = 2;
                            } else if (waitTicks > 20) {
                                return ActionOutcome.failure("Server did not populate the crafting result; ingredients may be missing");
                            }
                            return null;
                        }
                        waitTicks++;
                        if (waitTicks >= 2) {
                            phase = 0;
                        }
                        return null;
                    }
                };
            }
        };
    }

    private static LocalPlayer requirePlayer(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null) {
            throw new IllegalStateException("A playable world is required for crafting");
        }
        return minecraft.player;
    }

    private static ControlAction immediate(String type, String description, Operation operation) {
        return new ControlAction() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public String describe() {
                return description;
            }

            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface Operation {
        ActionOutcome run(ControlContext context);
    }
}
