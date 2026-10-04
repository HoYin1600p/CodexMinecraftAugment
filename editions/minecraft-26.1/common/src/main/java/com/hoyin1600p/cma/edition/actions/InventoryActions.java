package com.hoyin1600p.cma.edition.actions;

import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

final class InventoryActions {
    private static final int HOTBAR_SIZE = 9;
    private static final int MAIN_INVENTORY_END = 36;
    private static final int INVENTORY_MENU_HOTBAR_START = 36;
    private static final int SELECTION_CONFIRMATION_TICKS = 40;

    private InventoryActions() {
    }

    static void register(ActionCatalog.Builder builder) {
        builder.add("inventory.inspect", "inventory", true,
                "List the player's non-empty inventory slots (0-8 hotbar, 9-35 main) and the selected slot.",
                arguments -> SimpleAction.immediate("inventory.inspect", "Inspect inventory", context -> {
                    LocalPlayer player = Describe.requirePlayer(context.minecraft());
                    Inventory inventory = player.getInventory();
                    List<Map<String, Object>> slots = new ArrayList<>();
                    for (int slot = 0; slot < MAIN_INVENTORY_END; slot++) {
                        ItemStack stack = inventory.getItem(slot);
                        if (!stack.isEmpty()) {
                            Map<String, Object> entry = new LinkedHashMap<>();
                            entry.put("slot", slot);
                            entry.put("role", slot < HOTBAR_SIZE ? "hotbar" : "main");
                            entry.putAll(Describe.item(stack));
                            slots.add(entry);
                        }
                    }
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("selectedSlot", inventory.getSelectedSlot());
                    data.put("slots", slots);
                    return ActionOutcome.success("Inventory read", data);
                }));
        builder.add("inventory.select", "inventory", false,
                "Select an item by registry ID: pick it from the hotbar, swap it in from the main inventory, "
                        + "or in creative mode create a stack in the preferred hotbar slot.",
                arguments -> select(arguments.string("item"), arguments.integer("preferredHotbarSlot")),
                required("item", "string", "Item registry ID."),
                optional("preferredHotbarSlot", "integer", 0, "Hotbar destination when the item is not in the hotbar.")
                        .range(0, 8));
    }

    private static SimpleAction select(String itemId, int preferredHotbarSlot) {
        Identifier identifier = Identifier.tryParse(itemId);
        if (identifier == null || !BuiltInRegistries.ITEM.containsKey(identifier)) {
            throw new IllegalArgumentException("Unknown item: " + itemId);
        }
        Item item = BuiltInRegistries.ITEM.getValue(identifier);
        return new SimpleAction("inventory.select", "Select " + itemId, context -> {
            LocalPlayer player = Describe.requirePlayer(context.minecraft());
            Inventory inventory = player.getInventory();
            for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
                if (inventory.getItem(slot).is(item)) {
                    inventory.setSelectedSlot(slot);
                    return ActionRun.completed(ActionOutcome.success("Selected hotbar item",
                            Map.of("slot", slot, "source", "hotbar")));
                }
            }
            for (int slot = HOTBAR_SIZE; slot < MAIN_INVENTORY_END; slot++) {
                if (inventory.getItem(slot).is(item)) {
                    context.minecraft().gameMode.handleContainerInput(player.inventoryMenu.containerId, slot,
                            preferredHotbarSlot, ContainerInput.SWAP, player);
                    inventory.setSelectedSlot(preferredHotbarSlot);
                    return awaitSelection(item, preferredHotbarSlot, "main_inventory");
                }
            }
            if (!player.isCreative()) {
                throw new IllegalStateException(itemId + " is not in the inventory and the player is not in creative mode");
            }
            ItemStack stack = new ItemStack(item, item.getDefaultMaxStackSize());
            inventory.setItem(preferredHotbarSlot, stack.copy());
            context.minecraft().gameMode.handleCreativeModeItemAdd(stack, INVENTORY_MENU_HOTBAR_START + preferredHotbarSlot);
            inventory.setSelectedSlot(preferredHotbarSlot);
            return awaitSelection(item, preferredHotbarSlot, "creative");
        });
    }

    private static ActionRun awaitSelection(Item item, int slot, String source) {
        return new ActionRun() {
            private int elapsed;

            @Override
            public ActionOutcome tick(ActionContext context) {
                LocalPlayer player = Describe.requirePlayer(context.minecraft());
                if (player.getInventory().getItem(slot).is(item)) {
                    return ActionOutcome.success("Selected item", Map.of("slot", slot, "source", source));
                }
                if (++elapsed >= SELECTION_CONFIRMATION_TICKS) {
                    return ActionOutcome.failure("Hotbar slot " + slot + " did not receive the item");
                }
                return null;
            }
        };
    }
}
