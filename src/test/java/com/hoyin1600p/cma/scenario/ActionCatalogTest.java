package com.hoyin1600p.cma.scenario;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionCatalogTest {
    @Test
    void publishesCoreDiagnosticAndControlActions() {
        ActionCatalog catalog = new ActionCatalog();
        assertTrue(catalog.actionNames().contains("profile.timed"));
        assertTrue(catalog.actionNames().contains("diagnostics.bundle"));
        assertTrue(catalog.actionNames().contains("shader.set"));
        assertTrue(catalog.actionNames().contains("dh.rebuild"));
        assertTrue(catalog.actionNames().contains("assert.not_frozen"));
    }

    @Test
    void rejectsUnknownActions() {
        ActionCatalog catalog = new ActionCatalog();
        assertThrows(IllegalArgumentException.class, () -> catalog.create("runtime.exec", null));
    }
}
