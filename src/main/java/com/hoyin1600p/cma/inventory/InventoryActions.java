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

import java.util.LinkedHashMap;
import java.util.Map;

public final class InventoryActions {
    private InventoryActions() {
    }

    public static ControlAction inspect() {
        return immediate("inventory_inspect", "Inspect synchronized inventory and container slots", context ->
                ActionOutcome.success("Inspected inventory and container slots", Map.of(
                        "inventory", InventoryService.inspect(context.minecraft())
                )));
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
            if (slotIndex < 0 || slotIndex >= menu.slots.size()) {
                return ActionOutcome.failure("Menu slot is outside the current menu: " + slotIndex);
            }

            InventorySnapshot before = InventoryService.inspect(minecraft);
            if (expectedFingerprint != null && !expectedFingerprint.isBlank()
                    && !expectedFingerprint.equalsIgnoreCase(before.fingerprint())) {
                return ActionOutcome.failure("Inventory changed after inspection; request a fresh inventory snapshot");
            }

            Slot slot = menu.slots.get(slotIndex);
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
