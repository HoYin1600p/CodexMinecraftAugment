package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class WidgetIdentityTest {
    @Test
    void sameTargetSurvivesUnrelatedObservationFrames() {
        assertEquals(id("Start", "children/0", 10), id("Start", "children/0", 10));
    }

    @Test
    void labelPathAndGeometryChangesInvalidateTheId() {
        String original = id("Start", "children/0", 10);
        assertNotEquals(original, id("Delete", "children/0", 10));
        assertNotEquals(original, id("Start", "children/1", 10));
        assertNotEquals(original, id("Start", "children/0", 11));
    }

    private static String id(String label, String path, int x) {
        return WidgetIdentity.elementId("example.Menu", "button", label, path, "example.Button", x, 20, 100, 20);
    }
}
