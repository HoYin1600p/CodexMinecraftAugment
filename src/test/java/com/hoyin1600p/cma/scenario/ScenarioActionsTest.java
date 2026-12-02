package com.hoyin1600p.cma.scenario;

import net.minecraft.network.chat.TextComponent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScenarioActionsTest {
    @Test
    void screenDescriptionHandlesNullTitleWithoutThrowing() {
        assertEquals("com.example.ModScreen:",
                ScenarioActions.formatScreenDescription("com.example.ModScreen", null));
        assertEquals("com.example.ModScreen:Settings",
                ScenarioActions.formatScreenDescription("com.example.ModScreen", new TextComponent("Settings")));
    }
}
