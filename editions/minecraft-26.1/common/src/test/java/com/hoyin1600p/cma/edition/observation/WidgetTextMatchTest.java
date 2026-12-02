package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WidgetTextMatchTest {
    private static WidgetInspector.WidgetInfo widget(String id, String text, boolean visible, boolean active) {
        return new WidgetInspector.WidgetInfo(id, "children/" + id, "Button", "button", text, 0, 0, 20, 20,
                visible, active, false, false, true, Map.of());
    }

    @Test
    void theFirstVisibleActiveWidgetWithTheTextIsChosenCaseIgnored() {
        List<WidgetInspector.WidgetInfo> widgets = List.of(
                widget("hidden", "Claim", false, true),
                widget("inactive", "Claim", true, false),
                widget("claim", " claim ", true, true),
                widget("second", "CLAIM", true, true));

        assertEquals(Optional.of("claim"), WidgetTextMatch.firstElementId(widgets, "Claim"));
    }

    @Test
    void noMatchingWidgetIsEmpty() {
        List<WidgetInspector.WidgetInfo> widgets = List.of(widget("done", "Done", true, true), widget("blank", null, true, true));

        assertEquals(Optional.empty(), WidgetTextMatch.firstElementId(widgets, "Claim"));
    }

    @Test
    void blankOrNullTextNeverMatchesIconButtons() {
        List<WidgetInspector.WidgetInfo> widgets = List.of(
                widget("icon", "", true, true),
                widget("spaces", "   ", true, true),
                widget("done", "Done", true, true));

        assertEquals(Optional.empty(), WidgetTextMatch.firstElementId(widgets, null));
        assertEquals(Optional.empty(), WidgetTextMatch.firstElementId(widgets, ""));
        assertEquals(Optional.empty(), WidgetTextMatch.firstElementId(widgets, "   "));
    }
}
