package com.hoyin1600p.cma.edition.plan;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlanDefinitionTest {
    @Test
    void inheritsForgeDefaultsAndCleanupFailurePolicy() {
        PlanDefinition plan = PlanDefinition.parse("""
                {"name":"defaults","steps":[{"action":"wait"}],"cleanup":[{"action":"key.release_all"}]}
                """);
        assertEquals(1, plan.schemaVersion());
        assertEquals(1200, plan.steps().getFirst().monitor().deadlineTicks());
        assertEquals(20, plan.steps().getFirst().monitor().heartbeatTicks());
        assertEquals(0, plan.steps().getFirst().monitor().noProgressTicks());
        assertEquals(1, plan.steps().getFirst().retry().maxAttempts());
        assertEquals("attention", plan.steps().getFirst().onFailure());
        assertEquals("continue", plan.cleanup().getFirst().onFailure());
    }

    @Test
    void combinedMainAndCleanupLimitIs512() {
        JsonObject root = new JsonObject();
        root.addProperty("name", "bounded");
        JsonArray steps = new JsonArray();
        for (int index = 0; index < 511; index++) {
            JsonObject step = new JsonObject();
            step.addProperty("id", "s" + index);
            step.addProperty("action", "wait");
            steps.add(step);
        }
        root.add("steps", steps);
        JsonArray cleanup = new JsonArray();
        JsonObject release = new JsonObject();
        release.addProperty("id", "release");
        release.addProperty("action", "key.release_all");
        cleanup.add(release);
        root.add("cleanup", cleanup);
        assertEquals(511, PlanDefinition.parse(root).steps().size());
        JsonObject extra = release.deepCopy();
        extra.addProperty("id", "extra");
        cleanup.add(extra);
        assertThrows(IllegalArgumentException.class, () -> PlanDefinition.parse(root));
    }

    @Test
    void rejectsAmbiguousArgumentsDuplicateIdsAndMistypedPolicy() {
        for (String json : new String[] {
                "{\"steps\":[{\"action\":\"wait\",\"arguments\":{},\"args\":{}}]}",
                "{\"steps\":[{\"id\":\"same\",\"action\":\"wait\"}],\"cleanup\":[{\"id\":\"same\",\"action\":\"wait\"}]}",
                "{\"steps\":[{\"action\":\"wait\",\"retry\":{\"maxAttempts\":1.5}}]}",
                "{\"steps\":[{\"action\":\"wait\",\"retry\":{\"allowMutating\":\"true\"}}]}",
                "{\"steps\":[{\"action\":\"wait\",\"monitor\":{\"deadlineTick\":5}}]}",
                "{\"steps\":[{\"action\":\"wait\",\"arguments\":[]}]}",
                "{\"steps\":[{\"action\":\"wait\",\"onFailure\":\"ignore\"}]}",
                "{\"schemaVersion\":2,\"steps\":[{\"action\":\"wait\"}]}"
        }) {
            assertThrows(IllegalArgumentException.class, () -> PlanDefinition.parse(json), json);
        }
    }

    @Test
    void roundsRetryMillisecondsAndAcceptsContinueAndStop() {
        PlanDefinition plan = PlanDefinition.parse("""
                {"defaults":{"retryDelayMillis":51},"steps":[
                    {"action":"wait","onFailure":"continue"},
                    {"action":"wait","onFailure":"stop","retry":{"delayMillis":0}}]}
                """);
        assertEquals(2, plan.steps().getFirst().retry().delayTicks());
        assertEquals(0, plan.steps().get(1).retry().delayTicks());
        assertEquals("continue", plan.steps().getFirst().onFailure());
        assertEquals("stop", plan.steps().get(1).onFailure());
    }
}
