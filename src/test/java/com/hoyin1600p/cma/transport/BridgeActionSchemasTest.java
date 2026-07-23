package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.scenario.ActionCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeActionSchemasTest {
    @Test
    void coversEveryActionAndClassifiesSafety() {
        ActionCatalog catalog = new ActionCatalog();
        BridgeActionSchemas schemas = new BridgeActionSchemas(catalog);

        assertEquals(catalog.actionNames().size(), schemas.all().size());
        assertTrue(schemas.readOnlyActions().contains("diagnostics.snapshot"));
        assertFalse(schemas.readOnlyActions().contains("world.attack.entity"));
        assertNotNull(schemas.get("baritone.goto"));
        assertTrue(schemas.get("baritone.goto").arguments().stream()
                .anyMatch(argument -> argument.name().equals("radius") && !argument.required()));
    }
}
