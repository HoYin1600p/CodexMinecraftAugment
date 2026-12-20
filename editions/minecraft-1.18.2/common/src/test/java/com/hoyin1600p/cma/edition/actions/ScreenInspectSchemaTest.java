package com.hoyin1600p.cma.edition.actions;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class ScreenInspectSchemaTest {
    @Test
    void describeScreenMapIsFlatWithoutDoubleNesting() {
        Map<String, Object> closedFlat = Describe.screenMap(false, "", "", 0, 0, false);
        assertEquals(false, closedFlat.get("open"));
        assertEquals("", closedFlat.get("class"));
        assertEquals("", closedFlat.get("title"));
        assertEquals(0, closedFlat.get("width"));
        assertEquals(0, closedFlat.get("height"));
        assertEquals(false, closedFlat.get("pauseScreen"));
        assertFalse(closedFlat.containsKey("screen"));

        Map<String, Object> openFlat = Describe.screenMap(true, "example.MenuScreen", "Menu", 854, 480, true);
        assertEquals(true, openFlat.get("open"));
        assertEquals("example.MenuScreen", openFlat.get("class"));
        assertEquals("Menu", openFlat.get("title"));
        assertEquals(854, openFlat.get("width"));
        assertEquals(480, openFlat.get("height"));
        assertEquals(true, openFlat.get("pauseScreen"));
        assertFalse(openFlat.containsKey("screen"));
    }

    @Test
    void unifiedScreenInspectSchemaEmitsFlatAndNestedFieldsAndActionableWidgets() {
        Map<String, Object> closed = Describe.screenInspectMap(false, "", "", 0, 0, false);
        assertEquals(false, closed.get("open"));
        assertEquals("", closed.get("class"));
        assertEquals("", closed.get("title"));
        assertEquals(0, closed.get("width"));
        assertEquals(0, closed.get("height"));
        assertEquals(false, closed.get("pauseScreen"));
        Map<?, ?> closedNested = assertInstanceOf(Map.class, closed.get("screen"));
        assertEquals(false, closedNested.get("open"));
        assertEquals("none", closedNested.get("className"));
        assertEquals("", closedNested.get("title"));
        assertEquals(0, closedNested.get("width"));
        assertEquals(0, closedNested.get("height"));
        assertEquals(false, closedNested.get("pauseScreen"));

        Map<String, Object> closedInspect = new LinkedHashMap<>(closed);
        ScreenActions.putClosedWidgets(closedInspect);
        assertEquals(0, closedInspect.get("widgetCount"));
        assertEquals(List.of(), closedInspect.get("widgets"));
        assertEquals(false, closedInspect.get("truncated"));

        Map<String, Object> open = Describe.screenInspectMap(true, "example.MenuScreen", "Menu", 854, 480, true);
        assertEquals(true, open.get("open"));
        assertEquals("example.MenuScreen", open.get("class"));
        assertEquals("Menu", open.get("title"));
        assertEquals(854, open.get("width"));
        assertEquals(480, open.get("height"));
        assertEquals(true, open.get("pauseScreen"));
        Map<?, ?> openNested = assertInstanceOf(Map.class, open.get("screen"));
        assertEquals(true, openNested.get("open"));
        assertEquals("example.MenuScreen", openNested.get("className"));
        assertEquals("Menu", openNested.get("title"));
        assertEquals(854, openNested.get("width"));
        assertEquals(480, openNested.get("height"));
        assertEquals(true, openNested.get("pauseScreen"));

        Map<String, Object> enabled = ScreenActions.widgetEntry(0, "example.Button", "Play", 10, 20, 100, 20, true, true);
        assertEquals("example.Button", enabled.get("class"));
        assertEquals("example.Button", enabled.get("className"));
        assertEquals(true, enabled.get("actionable"));

        Map<String, Object> disabled = ScreenActions.widgetEntry(1, "example.Button", "Disabled", 10, 44, 100, 20, false, true);
        assertEquals(false, disabled.get("actionable"));

        Map<String, Object> hidden = ScreenActions.widgetEntry(2, "example.Button", "Hidden", 10, 68, 100, 20, true, false);
        assertEquals(false, hidden.get("actionable"));

        Map<String, Object> zeroSized = ScreenActions.widgetEntry(3, "example.Button", "Zero", 10, 92, 0, 20, true, true);
        assertEquals(false, zeroSized.get("actionable"));

        Map<String, Object> filtered = new LinkedHashMap<>();
        filtered.put("widgetCount", 4);
        filtered.put("widgets", List.of(enabled, disabled, hidden, zeroSized));
        ScreenTextInspect.filterActionable(filtered);
        List<?> kept = assertInstanceOf(List.class, filtered.get("widgets"));
        assertEquals(List.of(enabled), kept);
        assertEquals(1, kept.size());
        assertEquals(1, filtered.get("widgetCount"));
    }
}
