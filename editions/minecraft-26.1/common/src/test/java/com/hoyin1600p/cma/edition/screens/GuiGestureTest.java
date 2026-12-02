package com.hoyin1600p.cma.edition.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class GuiGestureTest {
    private static JsonArray points(String json) { return JsonParser.parseString(json).getAsJsonArray(); }

    @Test void supportsEveryForgeKindAndExtendsTimingToCoverEveryPoint() {
        for (String kind : List.of("hover", "click", "double_click", "drag")) {
            GuiGesture gesture = GuiGesture.parse(kind, points("[{\"x\":0,\"y\":1.5},{\"x\":2,\"y\":3},{\"x\":4,\"y\":5}]"), 0, 7, 2, 42);
            assertEquals(3, gesture.ticks());
            assertEquals(42, gesture.screenEpoch());
            assertEquals(new GuiGesture.Point(0, 1.5), gesture.points().getFirst());
            assertThrows(UnsupportedOperationException.class, () -> gesture.points().clear());
            gesture.requireInside(5, 6);
            assertThrows(IllegalArgumentException.class, () -> gesture.requireInside(4, 6));
            assertThrows(IllegalArgumentException.class, () -> gesture.requireInside(5, 5));
        }
        var forty = new GuiGesture("drag", java.util.Collections.nCopies(40, new GuiGesture.Point(1, 1)), 2, 0, 1, 0);
        assertEquals(40, forty.ticks());
    }

    @Test void rejectsUnboundedAndMalformedGesturesBeforeDispatch() {
        JsonArray one = points("[{\"x\":0,\"y\":0}]");
        assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("unknown", one, 0, 0, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("drag", one, 0, 0, 2, 1));
        for (int button : List.of(-1, 3)) assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("click", one, button, 0, 2, 1));
        for (int mask : List.of(-1, 8)) assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("click", one, 0, mask, 2, 1));
        for (int ticks : List.of(0, 41)) assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("click", one, 0, 0, ticks, 1));
        assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("click", one, 0, 0, 2, -1));
        assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("click", null, 0, 0, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("click", new JsonArray(), 0, 0, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> new GuiGesture("hover", java.util.Collections.nCopies(41, new GuiGesture.Point(0, 0)), 0, 0, 2, 1));
        for (String json : List.of("[null]", "[1]", "[{\"x\":1}]", "[{\"x\":1,\"y\":2,\"extra\":3}]",
                "[{\"x\":null,\"y\":2}]", "[{\"x\":\"1\",\"y\":2}]", "[{\"x\":true,\"y\":2}]",
                "[{\"x\":-1,\"y\":2}]", "[{\"x\":1e999,\"y\":2}]")) {
            assertThrows(IllegalArgumentException.class, () -> GuiGesture.parse("hover", points(json), 0, 0, 2, 1), json);
        }
        for (double value : List.of(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            assertThrows(IllegalArgumentException.class, () -> new GuiGesture("hover", List.of(new GuiGesture.Point(1, value)), 0, 0, 2, 1));
        }
    }

    @Test void hoverOwnershipExpiresAndCannotBeClearedByAnOldLease() {
        AtomicBoolean valid = new AtomicBoolean(true);
        GesturePointer first = GesturePointer.acquire(new GuiGesture.Point(1, 2), 1, valid::get);
        GesturePointer second = GesturePointer.acquire(new GuiGesture.Point(3, 4), 6, valid::get);
        try {
            first.close();
            assertEquals(new GuiGesture.Point(3, 4), GesturePointer.point());
            assertEquals(Boolean.FALSE, ScreenModifiers.keyDown(340));
            assertEquals(Boolean.TRUE, ScreenModifiers.keyDown(341));
            assertEquals(Boolean.TRUE, ScreenModifiers.keyDown(342));
            ScreenModifiers.with(1, () -> {
                assertEquals(Boolean.TRUE, ScreenModifiers.keyDown(340));
                assertEquals(Boolean.FALSE, ScreenModifiers.keyDown(341));
                return null;
            });
            assertEquals(Boolean.FALSE, ScreenModifiers.keyDown(340));
            valid.set(false);
            assertNull(GesturePointer.point());
            assertNull(ScreenModifiers.keyDown(340));
        } finally {
            first.close();
            second.close();
        }
        assertNull(GesturePointer.modifiers());
    }

    @Test void zeroModifierGesturePointerDoesNotOverrideHeldModifierKeys() {
        GesturePointer pointer = GesturePointer.acquire(new GuiGesture.Point(5, 6), 0, () -> true);
        try {
            assertEquals(new GuiGesture.Point(5, 6), GesturePointer.point());
            assertNull(ScreenModifiers.keyDown(340));
            assertNull(ScreenModifiers.keyDown(341));
            assertNull(ScreenModifiers.keyDown(342));
            assertNull(ScreenModifiers.keyDown(343));
        } finally {
            pointer.close();
        }
    }
}
