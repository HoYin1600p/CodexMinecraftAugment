package com.hoyin1600p.cma.edition.plan;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PlanLogicTest {
    @Test
    void substitutionPreservesTypesAndDoesNotMutateInput() {
        JsonObject input = object("""
                {"ticks":"${ticks}","nested":["${payload}"],"text":"count=${ticks}"}
                """);
        Map<String, JsonElement> variables = Map.of(
                "ticks", JsonParser.parseString("5"),
                "payload", JsonParser.parseString("{\"ready\":true}"));
        JsonObject result = PlanService.resolveObject(input, variables);
        assertTrue(result.getAsJsonPrimitive("ticks").isNumber());
        assertTrue(result.getAsJsonArray("nested").get(0).isJsonObject());
        assertEquals("count=5", result.get("text").getAsString());
        assertEquals("${ticks}", input.get("ticks").getAsString());
        assertThrows(IllegalArgumentException.class,
                () -> PlanService.resolveObject(object("{\"x\":\"${missing}\"}"), variables));
    }

    @Test
    void pathsTraverseRecordsListsAndBridgeTimestampValues() {
        Instant capturedAt = Instant.parse("2026-10-10T00:00:00Z");
        Map<String, Object> result = Map.of("data", Map.of("inventory",
                new Inventory(List.of(new Slot("minecraft:stone", 7))), "capturedAt", capturedAt));
        assertEquals("minecraft:stone", PlanVerifier.valueAt(result, "data.inventory.slots.0.item"));
        assertEquals(7, ((Number) PlanVerifier.valueAt(result, "data.inventory.slots.0.count")).intValue());
        assertNull(PlanVerifier.valueAt(result, "data.inventory.slots.9.item"));
        assertTrue(PlanVerifier.verify(object("""
                {"type":"result.field","path":"data.inventory.slots.0.count","equals":7}
                """), null, result, Map.of()).success());
        assertEquals(capturedAt, PlanVerifier.valueAt(result, "data.capturedAt"));
    }

    @Test
    void verifiesTypedVariablesAndRejectsUnsupportedPredicates() {
        assertTrue(PlanVerifier.verify(object("""
                {"type":"variable","name":"count","equals":7}
                """), null, Map.of(), Map.of("count", JsonParser.parseString("7"))).success());
        assertFalse(PlanVerifier.verify(object("""
                {"type":"variable","name":"count","equals":"7"}
                """), null, Map.of(), Map.of("count", JsonParser.parseString("7"))).success());
        assertThrows(IllegalArgumentException.class,
                () -> PlanVerifier.validate(object("{\"type\":\"shell.exec\"}")));
    }

    @Test
    void compactEventsContainOnlySortedDataKeys() {
        Map<String, Object> compact = PlanService.compactOutcome(Map.of("success", true,
                "message", "done", "data", Map.of("z", "large secret output", "a", List.of(1, 2))));
        assertEquals(List.of("a", "z"), compact.get("dataKeys"));
        assertFalse(compact.containsKey("data"));
    }

    @Test
    void eventCursorReportsEvictionAndAppliesBatchLimits() {
        PlanEventLog log = new PlanEventLog(2);
        JsonObject data = object("{\"value\":1}");
        log.publish("step.started", Map.of("value", data));
        log.publish("step.heartbeat", Map.of());
        log.publish("step.succeeded", Map.of());
        PlanEventLog.EventBatch batch = log.awaitAfter(0, 1, 0);
        assertEquals(2L, batch.oldestSequence());
        assertEquals(3L, batch.latestSequence());
        assertTrue(batch.truncated());
        assertEquals(2L, batch.events().getFirst().sequence());
        assertFalse(log.awaitAfter(2, 512, 0).truncated());
        assertTrue(log.awaitAfter(3, 512, 0).events().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> log.awaitAfter(-1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> log.awaitAfter(0, 513, 0));
        assertThrows(IllegalArgumentException.class, () -> log.awaitAfter(0, 1, 60001));
    }

    private static JsonObject object(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private record Slot(String item, int count) { }
    private record Inventory(List<Slot> slots) { }
}
