package com.hoyin1600p.cma.edition.observation;

/** Pure parsing/selection constraints shared by both Minecraft versions. */
public record HoverTarget(Integer menuId, Integer slotIndex, Double x, Double y, int modifiers, int settleFrames,
                          boolean includeText) {
    public HoverTarget(Integer menuId, Integer slotIndex, Double x, Double y, int modifiers, int settleFrames) {
        this(menuId, slotIndex, x, y, modifiers, settleFrames, false);
    }

    public HoverTarget {
        boolean slot = slotIndex != null;
        if (slot ? menuId == null || x != null || y != null : x == null || y == null) {
            throw new IllegalArgumentException("Specify menuId + slotIndex OR x + y (optional menuId guard), not both");
        }
        if (menuId != null && menuId < 0 || slot && slotIndex < 0 || modifiers < 0 || modifiers > 7
                || settleFrames < 2 || settleFrames > 60
                || x != null && (!Double.isFinite(x) || x < 0) || y != null && (!Double.isFinite(y) || y < 0)) {
            throw new IllegalArgumentException("Invalid hover target, modifiers (0..7), or settleFrames (2..60)");
        }
    }
}
