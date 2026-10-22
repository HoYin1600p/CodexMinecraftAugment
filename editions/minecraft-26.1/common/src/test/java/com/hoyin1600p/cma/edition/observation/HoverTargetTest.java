package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HoverTargetTest {
    @Test
    void acceptsSlotAndCoordinateSelectionsWithOptionalMenuGuard() {
        assertEquals(3, new HoverTarget(1, 3, null, null, 1, 2).slotIndex());
        assertEquals(5.0, new HoverTarget(null, null, 5.0, 9.0, 0, 60).x());
        assertEquals(1, new HoverTarget(1, null, 5.0, 9.0, 7, 2).menuId());
    }

    @Test
    void rejectsMixedIncompleteAndUnboundedSelections() {
        assertThrows(IllegalArgumentException.class, () -> new HoverTarget(null, 3, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> new HoverTarget(1, 3, 5.0, 9.0, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> new HoverTarget(null, null, 5.0, null, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> new HoverTarget(null, null, Double.NaN, 9.0, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> new HoverTarget(null, null, 5.0, 9.0, 8, 2));
        assertThrows(IllegalArgumentException.class, () -> new HoverTarget(null, null, 5.0, 9.0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new HoverTarget(1, -1, null, null, 1, 2));
    }
}
