package com.hoyin1600p.cma.inventory;

import java.util.List;

public record InventorySnapshot(
        boolean available,
        String screenClass,
        String menuClass,
        String menuType,
        int menuId,
        int stateId,
        int selectedHotbarSlot,
        StackInfo carried,
        List<SlotInfo> slots,
        String fingerprint
) {
    public static InventorySnapshot unavailable(String screenClass) {
        return new InventorySnapshot(
                false,
                screenClass,
                "none",
                "none",
                -1,
                -1,
                -1,
                StackInfo.empty(),
                List.of(),
                ""
        );
    }

    public record SlotInfo(
            int menuSlot,
            int containerSlot,
            String role,
            String slotClass,
            String containerClass,
            int x,
            int y,
            boolean active,
            boolean mayPickup,
            boolean mayPlaceCarried,
            StackInfo stack
    ) {
    }

    public record StackInfo(
            String itemId,
            int count,
            int damage,
            int maxDamage,
            int maxStackSize,
            String name,
            boolean customName,
            boolean enchanted,
            boolean hasTag
    ) {
        public static StackInfo empty() {
            return new StackInfo("minecraft:air", 0, 0, 0, 0, "", false, false, false);
        }
    }
}
