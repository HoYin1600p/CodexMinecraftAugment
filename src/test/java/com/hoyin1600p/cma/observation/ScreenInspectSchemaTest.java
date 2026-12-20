package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScreenInspectSchemaTest {
    @Test
    @SuppressWarnings("unchecked")
    void closedScreenEmitsBothFlatAndNestedShapes() {
        ObservationSnapshot.ScreenInfo screenInfo = new ObservationSnapshot.ScreenInfo("none", "", 427, 240, false);
        ObservationSnapshot.Viewport viewport = new ObservationSnapshot.Viewport(854, 480, 427, 240, 2.0);

        Map<String, Object> data = ObservationActions.buildScreenInspectData(
                false, 7L, screenInfo, viewport, "fp-closed", 0, List.of()
        );

        assertEquals(7L, data.get("screenEpoch"));
        assertEquals(false, data.get("open"));
        assertEquals("", data.get("class"));
        assertEquals("", data.get("title"));
        assertEquals(0, data.get("width"));
        assertEquals(0, data.get("height"));
        assertFalse((Boolean) data.get("pauseScreen"));
        Map<String, Object> nested = (Map<String, Object>) data.get("screen");
        assertEquals(false, nested.get("open"));
        assertEquals("none", nested.get("className"));
        assertEquals("", nested.get("title"));
        assertEquals(0, nested.get("width"));
        assertEquals(0, nested.get("height"));
        assertFalse((Boolean) nested.get("pauseScreen"));
        assertSame(viewport, data.get("viewport"));
        assertEquals("fp-closed", data.get("fingerprint"));
        assertEquals(0, data.get("widgetCount"));
        assertEquals(List.of(), data.get("widgets"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void openScreenEmitsBothFlatAndNestedShapes() {
        ObservationSnapshot.ScreenInfo screenInfo = new ObservationSnapshot.ScreenInfo(
                "net.minecraft.client.gui.screens.PauseScreen", "Game Menu", 427, 240, true
        );
        ObservationSnapshot.Viewport viewport = new ObservationSnapshot.Viewport(854, 480, 427, 240, 2.0);
        ObservationSnapshot.WidgetInfo widget = new ObservationSnapshot.WidgetInfo(
                "children/0", "children/0", "net.minecraft.client.gui.components.Button", "button",
                "Back to Game", 113, 60, 200, 20, true, true, false, false, true, Map.of()
        );

        Map<String, Object> data = ObservationActions.buildScreenInspectData(
                true, 12L, screenInfo, viewport, "fp-open", 1, List.of(widget)
        );

        assertEquals(12L, data.get("screenEpoch"));
        assertTrue((Boolean) data.get("open"));
        assertEquals("net.minecraft.client.gui.screens.PauseScreen", data.get("class"));
        assertEquals("Game Menu", data.get("title"));
        assertEquals(427, data.get("width"));
        assertEquals(240, data.get("height"));
        assertTrue((Boolean) data.get("pauseScreen"));
        Map<String, Object> nested = (Map<String, Object>) data.get("screen");
        assertTrue((Boolean) nested.get("open"));
        assertEquals("net.minecraft.client.gui.screens.PauseScreen", nested.get("className"));
        assertEquals("Game Menu", nested.get("title"));
        assertEquals(427, nested.get("width"));
        assertEquals(240, nested.get("height"));
        assertTrue((Boolean) nested.get("pauseScreen"));
        assertSame(viewport, data.get("viewport"));
        assertEquals("fp-open", data.get("fingerprint"));
        assertEquals(1, data.get("widgetCount"));
        assertEquals(List.of(widget), data.get("widgets"));
    }
}
