package com.hoyin1600p.cma.edition.task;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hoyin1600p.cma.edition.actions.ActionCatalog;
import com.hoyin1600p.cma.edition.actions.ArgumentSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TaskActionSchemaTest {
    @Test
    void publishesForgeTaskDefaultsAndReadOnlyFlags() {
        ActionCatalog catalog = ActionCatalog.standard();
        assertFalse(catalog.isReadOnly("task.begin"));
        assertTrue(catalog.isReadOnly("task.status"));
        assertFalse(catalog.isReadOnly("task.complete"));
        assertFalse(catalog.isReadOnly("task.abort"));
        var arguments = catalog.schema("task.begin").arguments();
        assertEquals(12, arguments.size());
        for (String name : List.of("requiredItems", "completionItems", "completionDeltas")) {
            ArgumentSchema argument = arguments.stream().filter(value -> value.name().equals(name)).findFirst().orElseThrow();
            assertEquals("object", argument.type());
            assertEquals(Map.of(), argument.defaultValue());
            assertFalse(argument.required());
        }
        assertEquals("requested", catalog.schema("task.abort").arguments().getFirst().defaultValue());
        assertNotNull(catalog.create("task.begin", new JsonObject()));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("task.begin",
                JsonParser.parseString("{\"completionDeltas\":{\"minecraft:stone\":1.5}}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class, () -> catalog.create("task.begin",
                JsonParser.parseString("{\"requiredItems\":[1]}").getAsJsonObject()));
    }
}
