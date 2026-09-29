package com.hoyin1600p.cma.inventory;

import java.util.List;
import java.util.Map;

public record InventorySnapshot(
        boolean available,
        String screenClass,
        String menuClass,
        String menuType,
        int menuId,
        int stateId,
        int selectedHotbarSlot,
        StackInfo selectedHotbarStack,
        StackInfo carried,
        List<SlotInfo> slots,
        String fingerprint,
        SlotCoverage slotCoverage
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
                StackInfo.empty(),
                List.of(),
                "",
                SlotCoverage.notApplicable()
        );
    }

    /**
     * Coverage of synchronized slots kept outside {@code menu.slots} by a known mod menu. {@code status} is
     * {@code not_applicable} for menus without such slots; otherwise {@code extraSlots} counts exposed extra slots and
     * {@code reason} explains why a tab's slots are, or are not, exposed.
     */
    public record SlotCoverage(String adapter, String status, String reason, int extraSlots) {
        public static SlotCoverage notApplicable() {
            return new SlotCoverage("none", "not_applicable", "", 0);
        }

        public boolean applicable() {
            return !"not_applicable".equals(status);
        }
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
            boolean hasTag,
            String nbtSnbt,
            Map<String, Object> nbt
    ) {
        public static StackInfo empty() {
            return new StackInfo(
                    "minecraft:air", 0, 0, 0, 0, "", false, false, false, "", Map.of()
            );
        }
    }
}
