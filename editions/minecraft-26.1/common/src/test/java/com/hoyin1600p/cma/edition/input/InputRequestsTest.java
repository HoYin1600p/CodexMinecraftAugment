package com.hoyin1600p.cma.edition.input;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.edition.screens.GuiGesture;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InputRequestsTest {
    @Test void acceptsOmittedAndEmptyApplyKeys() {
        assertEquals(Map.of(), InputRequests.keyStates(null));
        assertEquals(Map.of(), InputRequests.keyStates(new JsonObject()));
    }

    @Test void copiesBooleanStatesWithoutCoercionOrReordering() {
        JsonObject keys = JsonParser.parseString("{\"key.forward\":true,\"key.jump\":false}").getAsJsonObject();
        Map<String, Boolean> states = InputRequests.keyStates(keys);
        keys.addProperty("key.forward", false);
        assertEquals(Map.of("key.forward", true, "key.jump", false), states);
        assertEquals(List.of("key.forward", "key.jump"), List.copyOf(states.keySet()));
        assertThrows(UnsupportedOperationException.class, () -> states.put("key.sprint", true));
    }

    @Test void rejectsMalformedApplyEntries() {
        for (String json : List.of("{\" \":true}", "{\"key.jump\":\"true\"}",
                "{\"key.jump\":1}", "{\"key.jump\":null}", "{\"key.jump\":{}}", "{\"key.jump\":[]}")) {
            assertThrows(IllegalArgumentException.class,
                    () -> InputRequests.keyStates(JsonParser.parseString(json).getAsJsonObject()));
        }
    }

    @Test void boundsPulseKeysAndRequiresStringNames() {
        assertThrows(IllegalArgumentException.class, () -> InputRequests.pulseKeys(null));
        JsonArray keys = new JsonArray();
        assertThrows(IllegalArgumentException.class, () -> InputRequests.pulseKeys(keys));
        keys.add("key.jump");
        assertEquals(List.of("key.jump"), InputRequests.pulseKeys(keys));
        while (keys.size() < 16) keys.add("key.forward");
        assertEquals(16, InputRequests.pulseKeys(keys).size());
        keys.add("key.sprint");
        assertThrows(IllegalArgumentException.class, () -> InputRequests.pulseKeys(keys));
        for (String json : List.of("[true]", "[1]", "[null]", "[{}]", "[[]]", "[\" \"]")) {
            assertThrows(IllegalArgumentException.class,
                    () -> InputRequests.pulseKeys(JsonParser.parseString(json).getAsJsonArray()));
        }
    }

    @Test void copiesPulseNamesAndPreservesOrder() {
        JsonArray keys = new JsonArray();
        keys.add("key.forward");
        keys.add("key.jump");
        List<String> parsed = InputRequests.pulseKeys(keys);
        keys.set(0, JsonNull.INSTANCE);
        assertEquals(List.of("key.forward", "key.jump"), parsed);
        assertThrows(UnsupportedOperationException.class, () -> parsed.add("key.sprint"));
    }

    @Test void endsPulseAtEitherTickLimitOrWallClockDeadline() {
        assertTrue(InputRequests.pulseFinished(1, 1, 0));
        assertFalse(InputRequests.pulseFinished(39, 40, 1_999_999_999L));
        assertTrue(InputRequests.pulseFinished(40, 40, 0));
        assertTrue(InputRequests.pulseFinished(1, 40, 2_000_000_000L));
        assertTrue(InputRequests.pulseFinished(1, 40, 3_000_000_000L));
    }

    @Test void rawKeyCursorCoordinatesComeAsAPair() {
        assertNull(InputRequests.rawKeyCursor(null, null));
        assertThrows(IllegalArgumentException.class, () -> InputRequests.rawKeyCursor(100.0, null));
        assertThrows(IllegalArgumentException.class, () -> InputRequests.rawKeyCursor(null, 100.0));
        assertEquals(new GuiGesture.Point(0, 5.5), InputRequests.rawKeyCursor(0.0, 5.5));
    }

    @Test void rawKeyCursorCoordinatesMustBeFiniteAndNotNegative() {
        for (double value : new double[] {-1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> InputRequests.rawKeyCursor(value, 5.0));
            assertThrows(IllegalArgumentException.class, () -> InputRequests.rawKeyCursor(5.0, value));
        }
    }

    @Test void rawKeyCursorMustLieInsideTheGui() {
        GuiGesture.Point corner = new GuiGesture.Point(319.5, 239.5);
        assertDoesNotThrow(() -> InputRequests.requireRawKeyCursorInsideGui(corner, 320, 240));
        assertThrows(IllegalArgumentException.class,
                () -> InputRequests.requireRawKeyCursorInsideGui(new GuiGesture.Point(320, 10), 320, 240));
        assertThrows(IllegalArgumentException.class,
                () -> InputRequests.requireRawKeyCursorInsideGui(new GuiGesture.Point(10, 240), 320, 240));
    }

    @Test void rejectsAnglesThatCannotBeRepresentedAsMinecraftFloats() {
        assertEquals(-90.0F, InputRequests.rotation(-90));
        assertEquals(180.0F, InputRequests.rotation(180));
        for (double value : new double[] {Double.MAX_VALUE, -Double.MAX_VALUE, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> InputRequests.rotation(value));
        }
    }
}
