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
        assertEquals(193, schemas.all().size());
        assertTrue(schemas.readOnlyActions().contains("diagnostics.snapshot"));
        assertFalse(schemas.readOnlyActions().contains("world.attack.entity"));
        assertNotNull(schemas.get("baritone.goto"));
        assertNotNull(schemas.get("baritone.status"));
        assertTrue(schemas.readOnlyActions().contains("baritone.status"));
        assertEquals("navigation", schemas.get("baritone.status").category());
        assertEquals("Read embedded Baritone runtime, pathing and policy state.", schemas.get("baritone.status").summary());
        assertTrue(schemas.get("baritone.status").arguments().isEmpty());
        assertEquals("none", schemas.get("baritone.status").focusRequirement());
        assertNotNull(schemas.get("benchmark.run"));
        assertTrue(schemas.readOnlyActions().contains("benchmark.status"));
        assertFalse(schemas.readOnlyActions().contains("benchmark.run"));
        assertFalse(schemas.readOnlyActions().contains("client.quit"));
        assertTrue(schemas.readOnlyActions().contains("jei.status"));
        assertTrue(schemas.readOnlyActions().contains("jei.categories"));
        assertTrue(schemas.readOnlyActions().contains("jei.recipes"));
        assertFalse(schemas.readOnlyActions().contains("jei.show"));
        assertFalse(schemas.readOnlyActions().contains("jei.filter"));
        assertTrue(schemas.readOnlyActions().contains("inventory.inspect"));
        assertTrue(schemas.readOnlyActions().contains("state.chat"));
        assertTrue(schemas.readOnlyActions().contains("state.players"));
        assertTrue(schemas.readOnlyActions().contains("state.full"));
        assertFalse(schemas.readOnlyActions().contains("input.apply"));
        assertFalse(schemas.readOnlyActions().contains("mouse.scroll"));
        assertFalse(schemas.readOnlyActions().contains("inventory.click"));
        assertFalse(schemas.readOnlyActions().contains("observe.click_current"));
        assertNotNull(schemas.get("screen.enter_world"));
        assertFalse(schemas.readOnlyActions().contains("screen.respawn"));
        assertFalse(schemas.readOnlyActions().contains("screen.connect"));
        assertEquals("focused", schemas.get("screen.connect").focusRequirement());
        assertEquals("focused", schemas.get("screen.respawn").focusRequirement());
        assertTrue(schemas.readOnlyActions().contains("clipboard.get"));
        assertFalse(schemas.readOnlyActions().contains("clipboard.set"));
        assertTrue(com.hoyin1600p.cma.control.BackgroundCapabilities.allows("clipboard.set"));
        assertTrue(schemas.get("ui.replace_text").arguments().stream()
                .filter(argument -> argument.name().equals("x") || argument.name().equals("y"))
                .allMatch(argument -> !argument.required() && argument.type().equals("integer")));
        assertEquals(2, schemas.get("ui.replace_text").arguments().stream()
                .filter(argument -> argument.name().equals("x") || argument.name().equals("y")).count());
        assertTrue(schemas.get("ui.click").arguments().stream()
                .anyMatch(argument -> argument.name().equals("modifiers") && !argument.required()));
        assertTrue(schemas.get("ui.scroll").arguments().stream()
                .anyMatch(argument -> argument.name().equals("modifiers") && !argument.required()));
        assertTrue(schemas.get("screen.create_world").arguments().stream()
                .anyMatch(argument -> argument.name().equals("name") && argument.required()));
        assertEquals(java.util.List.of("default", "flat", "large_biomes", "amplified", "debug"),
                schemas.get("screen.create_world").arguments().stream()
                        .filter(argument -> argument.name().equals("worldType")).findFirst().orElseThrow().enumValues());
        assertFalse(schemas.readOnlyActions().contains("screen.create_world"));
        assertEquals("focused", schemas.get("screen.create_world").focusRequirement());
        assertNotNull(schemas.get("world.aim.point"));
        assertFalse(schemas.readOnlyActions().contains("world.aim.point"));
        assertTrue(schemas.get("baritone.goto").arguments().stream()
                .anyMatch(argument -> argument.name().equals("radius") && !argument.required()));
        assertTrue(schemas.get("command").arguments().stream()
                .anyMatch(argument -> argument.name().equals("allowUnverified")
                        && !argument.required() && Boolean.FALSE.equals(argument.defaultValue())));
    }

    @Test
    void classifiesVaultReadsAsReadOnlyAndVaultWritesAsMutations() {
        BridgeActionSchemas schemas = new BridgeActionSchemas(new ActionCatalog());
        java.util.List<String> reads = java.util.List.of("vault.status", "vault.state", "vault.cake",
                "vault.room.scan", "vault.modifiers.available", "vault.template_cache");
        java.util.List<String> writes = java.util.List.of("vault.time.add", "vault.time.set", "vault.time.hold",
                "vault.modifier.add", "vault.modifier.remove", "vault.objective.complete", "vault.exit",
                "vault.teleport", "vault.portal.enter", "vault.claim_summaries");
        for (String name : reads) {
            assertTrue(schemas.readOnlyActions().contains(name), name);
            assertEquals("vault", schemas.get(name).category(), name);
        }
        for (String name : writes) {
            assertFalse(schemas.readOnlyActions().contains(name), name);
            assertEquals("vault", schemas.get(name).category(), name);
            assertEquals("none", schemas.get(name).focusRequirement(), name);
        }
        long vaultActions = schemas.all().stream().filter(schema -> schema.name().startsWith("vault.")).count();
        assertEquals(reads.size() + writes.size(), vaultActions);
    }
}
