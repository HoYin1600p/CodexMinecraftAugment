package com.hoyin1600p.cma.inventory;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.LinkedHashMap;
import java.util.Map;

public final class InventoryActions {
    private InventoryActions() {
    }

    public static ControlAction inspect() {
        return inspect(false);
    }

    public static ControlAction inspect(boolean compact) {
        return immediate("inventory_inspect", "Inspect synchronized inventory and container slots", context -> {
            InventorySnapshot snapshot = InventoryService.inspect(context.minecraft());
            return ActionOutcome.success("Inspected inventory and container slots", Map.of(
                    "inventory", compact ? InventoryService.compact(snapshot) : snapshot));
        });
    }

    public static ControlAction select(String itemId, int preferredHotbarSlot) {
        if (preferredHotbarSlot < 0 || preferredHotbarSlot > 8) {
            throw new IllegalArgumentException("preferredHotbarSlot must be between 0 and 8");
        }
        ResourceLocation requested = ResourceLocation.parse(itemId);
        return immediate("inventory_select", "Select " + itemId + " in the hotbar", context -> {
            Minecraft minecraft = context.minecraft();
            LocalPlayer player = minecraft.player;
            if (player == null || minecraft.gameMode == null) {
                return ActionOutcome.failure("No playable client world is loaded");
            }
            if (minecraft.screen != null) {
                return ActionOutcome.failure("Close the current screen before selecting a hotbar item");
            }

            int inventoryIndex = -1;
            for (int index = 0; index < player.getInventory().items.size(); index++) {
                ResourceLocation actual = ForgeRegistries.ITEMS.getKey(player.getInventory().items.get(index).getItem());
                if (requested.equals(actual)) {
                    inventoryIndex = index;
                    break;
                }
            }
            if (inventoryIndex < 0) {
                return ActionOutcome.failure("Player inventory does not contain " + itemId);
            }

            int selectedSlot = inventoryIndex;
            if (inventoryIndex > 8) {
                AbstractContainerMenu menu = player.inventoryMenu;
                int menuSlot = -1;
                for (int index = 0; index < menu.slots.size(); index++) {
                    Slot slot = menu.slots.get(index);
                    if (slot.container == player.getInventory() && slot.getContainerSlot() == inventoryIndex) {
                        menuSlot = index;
                        break;
                    }
                }
                if (menuSlot < 0) {
                    return ActionOutcome.failure("Unable to resolve the inventory menu slot for " + itemId);
                }
                minecraft.gameMode.handleInventoryMouseClick(
                        menu.containerId, menuSlot, preferredHotbarSlot, ClickType.SWAP, player);
                selectedSlot = preferredHotbarSlot;
            }
            player.getInventory().selected = selectedSlot;
            return ActionOutcome.success("Selected inventory item", Map.of(
                    "item", itemId,
                    "sourceInventorySlot", inventoryIndex,
                    "selectedHotbarSlot", selectedSlot
            ));
        });
    }

    public static ControlAction click(
            int menuId,
            int slotIndex,
            int button,
            ClickType clickType,
            String expectedFingerprint,
            String expectedItem,
            Integer expectedCount,
            String expectedCarriedItem
    ) {
        return immediate("inventory_click", "Click synchronized menu slot " + slotIndex, context -> {
            Minecraft minecraft = context.minecraft();
            LocalPlayer player = minecraft.player;
            if (player == null || minecraft.gameMode == null) {
                return ActionOutcome.failure("No playable client world is loaded");
            }

            AbstractContainerMenu menu = player.containerMenu;
            if (menu.containerId != menuId) {
                return ActionOutcome.failure("Menu changed; expected ID " + menuId + " but found " + menu.containerId);
            }
            Slot slot = InventoryService.clickableSlot(menu, slotIndex);
            if (slot == null) {
                return ActionOutcome.failure("Menu slot is outside the current menu or not exposed: " + slotIndex);
            }

            InventorySnapshot before = InventoryService.inspect(minecraft);
            if (expectedFingerprint != null && !expectedFingerprint.isBlank()
                    && !expectedFingerprint.equalsIgnoreCase(before.fingerprint())) {
                return ActionOutcome.failure("Inventory changed after inspection; request a fresh inventory snapshot");
            }

            InventorySnapshot.StackInfo stack = InventoryService.describe(slot.getItem());
            InventorySnapshot.StackInfo carried = before.carried();
            if (expectedItem != null && !expectedItem.isBlank() && !expectedItem.equals(stack.itemId())) {
                return ActionOutcome.failure(
                        "Slot item changed; expected " + expectedItem + " but found " + stack.itemId()
                );
            }
            if (expectedCount != null && expectedCount != stack.count()) {
                return ActionOutcome.failure(
                        "Slot count changed; expected " + expectedCount + " but found " + stack.count()
                );
            }
            if (expectedCarriedItem != null && !expectedCarriedItem.isBlank()
                    && !expectedCarriedItem.equals(carried.itemId())) {
                return ActionOutcome.failure(
                        "Carried item changed; expected " + expectedCarriedItem + " but found " + carried.itemId()
                );
            }

            minecraft.gameMode.handleInventoryMouseClick(
                    menu.containerId,
                    slotIndex,
                    button,
                    clickType,
                    player
            );

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("menuId", menuId);
            data.put("menuClass", menu.getClass().getName());
            data.put("slotIndex", slotIndex);
            data.put("button", button);
            data.put("clickType", clickType.name());
            data.put("dispatchRoute", "vanilla_menu_packet");
            data.put("verificationRequired", true);
            data.put("customScreenHandlerInvoked", false);
            data.put("slotBefore", stack);
            data.put("carriedBefore", carried);
            return ActionOutcome.success("Sent guarded inventory click", data);
        });
    }

    private static ControlAction immediate(String type, String description, ImmediateOperation operation) {
        return new DescribedAction(type, description) {
            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface ImmediateOperation {
        ActionOutcome run(ControlContext context);
    }

    private abstract static class DescribedAction implements ControlAction {
        private final String type;
        private final String description;

        private DescribedAction(String type, String description) {
            this.type = type;
            this.description = description;
        }

        @Override
        public final String type() {
            return type;
        }

        @Override
        public final String describe() {
            return description;
        }
    }
}
