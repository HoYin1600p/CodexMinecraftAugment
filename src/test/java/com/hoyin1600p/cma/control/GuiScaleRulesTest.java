package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiScaleRulesTest {
    @Test
    void acceptsAutoAndEveryScaleUpToTheFramebufferMaximum() {
        assertTrue(GuiScaleRules.rejection(GuiScaleRules.AUTO, 4, 1920, 1080).isEmpty());
        assertTrue(GuiScaleRules.rejection(1, 4, 1920, 1080).isEmpty());
        assertTrue(GuiScaleRules.rejection(4, 4, 1920, 1080).isEmpty());
    }

    @Test
    void rejectsAScaleAboveTheMaximumWithTheMaximumAndFramebuffer() {
        String message = GuiScaleRules.rejection(5, 4, 1920, 1080).orElseThrow();
        assertTrue(message.contains("maximum 4"), message);
        assertTrue(message.contains("1920x1080"), message);
        assertTrue(message.contains("0 (Auto)"), message);
    }

    @Test
    void rejectsANegativeScale() {
        assertTrue(GuiScaleRules.rejection(-1, 4, 1920, 1080).orElseThrow().contains("got -1"));
    }

    @Test
    void viewportUsesTheScreenInspectKeys() {
        Map<String, Object> viewport = GuiScaleRules.viewport(1920, 1080, 640, 360, 3);
        assertEquals(List.of("framebufferWidth", "framebufferHeight", "guiWidth", "guiHeight", "guiScale"),
                List.copyOf(viewport.keySet()));
        assertEquals(640, viewport.get("guiWidth"));
        assertEquals(3, viewport.get("guiScale"));
    }
}
