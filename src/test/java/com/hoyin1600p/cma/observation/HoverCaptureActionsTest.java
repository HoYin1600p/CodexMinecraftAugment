package com.hoyin1600p.cma.observation;

import com.google.gson.JsonParser;
import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HoverCaptureActionsTest {
    @Test void acceptsGuardedSlotOrCoordinates() {
        assertDoesNotThrow(() -> HoverCaptureActions.validate(0, 9, null, null, 1, 2));
        assertDoesNotThrow(() -> HoverCaptureActions.validate(null, null, 10.0, 20.0, 0, 60));
        assertDoesNotThrow(() -> HoverCaptureActions.validate(3, null, 10.0, 20.0, 7, 2));
    }

    @Test void rejectsMissingAmbiguousOrUnsafeTargets() {
        assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(null, 9, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(0, 9, 1.0, 2.0, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(null, null, 1.0, null, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(-1, 9, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(0, -1, null, null, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(null, null, -1.0, 2.0, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(null, null, Double.NaN, 2.0, 1, 2));
    }

    @Test void rejectsUnsupportedModifiersAndUnboundedFrameCounts() {
        for (int mask : new int[]{-1, 8, 15})
            assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(0, 9, null, null, mask, 2));
        for (int frames : new int[]{0, 1, 61, Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class, () -> HoverCaptureActions.validate(0, 9, null, null, 1, frames));
    }

    @Test void catalogDefaultsAndSchemaRequireMutationAuthorization() {
        ActionCatalog catalog = new ActionCatalog();
        assertEquals("observe.hover_capture", catalog.create("observe.hover_capture",
                JsonParser.parseString("{\"menuId\":0,\"slotIndex\":9}").getAsJsonObject()).type());
        assertThrows(IllegalArgumentException.class, () -> catalog.create("observe.hover_capture", null));
        BridgeActionSchemas schemas = new BridgeActionSchemas(catalog);
        assertFalse(schemas.readOnlyActions().contains("observe.hover_capture"));
        assertEquals("visible", schemas.get("observe.hover_capture").focusRequirement());
        assertTrue(schemas.get("observe.hover_capture").arguments().stream()
                .anyMatch(a -> a.name().equals("modifiers") && Integer.valueOf(1).equals(a.defaultValue())));
    }
}
