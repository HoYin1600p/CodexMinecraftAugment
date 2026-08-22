package com.hoyin1600p.cma.plan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanDefinitionTest {
    @Test
    void parsesMonitoringRetryVariablesAndVerification() {
        PlanDefinition definition = PlanDefinition.parse("""
                {
                  "schemaVersion": 1,
                  "name": "native-smoke",
                  "variables": {"targetX": 12},
                  "defaults": {"heartbeatTicks": 10, "noProgressTicks": 80},
                  "steps": [{
                    "id": "move",
                    "action": "teleport",
                    "arguments": {"x": "${targetX}", "y": 80, "z": 4, "yaw": 0, "pitch": 0},
                    "retry": {"maxAttempts": 2, "delayTicks": 5, "allowMutating": true},
                    "monitor": {"deadlineTicks": 200},
                    "verify": {"type": "player.position", "x": 12, "y": 80, "z": 4},
                    "onFailure": "attention"
                  }],
                  "cleanup": [{"id":"release","action":"key.release_all"}]
                }
                """);

        assertEquals("native-smoke", definition.name());
        assertEquals(10, definition.steps().get(0).monitor().heartbeatTicks());
        assertEquals(80, definition.steps().get(0).monitor().noProgressTicks());
        assertEquals(200, definition.steps().get(0).monitor().deadlineTicks());
        assertEquals(2, definition.steps().get(0).retry().maxAttempts());
        assertTrue(definition.steps().get(0).retry().allowMutating());
        assertEquals("player.position", definition.steps().get(0).verify().get("type").getAsString());
    }

    @Test
    void rejectsDuplicateStepIdsAndUnboundedValues() {
        assertThrows(IllegalArgumentException.class, () -> PlanDefinition.parse("""
                {"schemaVersion":1,"name":"bad","steps":[
                  {"id":"same","action":"wait","arguments":{"ticks":1}},
                  {"id":"same","action":"wait","arguments":{"ticks":1}}
                ]}
                """));
        assertThrows(IllegalArgumentException.class, () -> PlanDefinition.parse("""
                {"schemaVersion":1,"name":"bad","defaults":{"maxAttempts":11},
                 "steps":[{"id":"wait","action":"wait","arguments":{"ticks":1}}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> PlanDefinition.parse("""
                {"schemaVersion":1,"name":"bad","steps":[
                  {"id":"wait","action":"wait","arguments":{"ticks":1},"heartbetTicks":20}
                ]}
                """));
    }
}
