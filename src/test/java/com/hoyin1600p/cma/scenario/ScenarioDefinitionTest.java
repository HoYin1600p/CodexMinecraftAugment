package com.hoyin1600p.cma.scenario;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenarioDefinitionTest {
    @Test
    void parsesStepsCleanupAndDefaults() {
        ScenarioDefinition definition = ScenarioDefinition.parse("""
                {
                  "name": "test",
                  "steps": [
                    {"label":"wait one tick", "action":"wait", "args":{"ticks":1}}
                  ],
                  "cleanup": [
                    {"action":"key.release_all"}
                  ]
                }
                """);

        assertEquals(ScenarioDefinition.CURRENT_SCHEMA_VERSION, definition.schemaVersion());
        assertTrue(definition.stopOnFailure());
        assertTrue(definition.restoreState());
        assertEquals(1, definition.steps().size());
        assertEquals("wait one tick", definition.steps().get(0).label());
        assertEquals(1, definition.steps().get(0).arguments().get("ticks").getAsInt());
        assertTrue(definition.cleanup().get(0).continueOnFailure());
    }

    @Test
    void rejectsUnknownSchema() {
        assertThrows(IllegalArgumentException.class, () -> ScenarioDefinition.parse("""
                {"schemaVersion":2,"name":"future","steps":[{"action":"wait"}]}
                """));
    }

    @Test
    void rejectsInvalidActionNames() {
        assertThrows(IllegalArgumentException.class, () -> ScenarioDefinition.parse("""
                {"name":"bad","steps":[{"action":"../escape"}]}
                """));
    }

    @Test
    void rejectsEmptyScenario() {
        assertThrows(IllegalArgumentException.class, () -> ScenarioDefinition.parse("""
                {"name":"empty","steps":[]}
                """));
    }
}
