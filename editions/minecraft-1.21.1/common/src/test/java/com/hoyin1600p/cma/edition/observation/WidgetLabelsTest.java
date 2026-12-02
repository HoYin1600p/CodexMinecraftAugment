package com.hoyin1600p.cma.edition.observation;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WidgetLabelsTest {
    @Test
    void widgetWithoutMessageReadsAsEmptyText() {
        assertEquals("", WidgetLabels.text(null));
    }

    @Test
    void widgetMessageReadsAsItsString() {
        assertEquals("Save", WidgetLabels.text(Component.literal("Save")));
    }
}
