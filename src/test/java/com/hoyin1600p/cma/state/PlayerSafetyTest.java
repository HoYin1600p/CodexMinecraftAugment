package com.hoyin1600p.cma.state;

import com.hoyin1600p.cma.control.SafeTeleportRules;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PlayerSafetyTest {
    @Test
    void exhaustingFloorSearchWithoutSolidBlockMarksFloorUnknown() {
        Map<String, Object> result = PlayerSafety.scanFloorBelow(100, -64, y -> true, y -> false);

        assertEquals(SafeTeleportRules.FLOOR_SEARCH_BLOCKS, result.get("airBelow"));
        assertEquals(false, result.get("floorKnown"));
        assertEquals(false, result.get("overVoid"));
    }

    @Test
    void reachingWorldBottomMarksOverVoidAndFloorUnknown() {
        Map<String, Object> result = PlayerSafety.scanFloorBelow(-54, -64, y -> true, y -> false);

        assertEquals(10, result.get("airBelow"));
        assertEquals(false, result.get("floorKnown"));
        assertEquals(true, result.get("overVoid"));
    }

    @Test
    void solidFloorWithinSearchMarksFloorKnown() {
        Map<String, Object> result = PlayerSafety.scanFloorBelow(70, -64, y -> true, y -> y == 66);

        assertEquals(3, result.get("airBelow"));
        assertEquals(true, result.get("floorKnown"));
        assertEquals(false, result.get("overVoid"));
    }

    @Test
    void unloadedBlockStopsSearchWithFloorUnknown() {
        Map<String, Object> result = PlayerSafety.scanFloorBelow(70, -64, y -> y > 67, y -> false);

        assertEquals(2, result.get("airBelow"));
        assertEquals(false, result.get("floorKnown"));
        assertEquals(false, result.get("overVoid"));
    }
}
