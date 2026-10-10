package com.hoyin1600p.cma.edition.task;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TaskContractTest {
    @Test
    void parsesCountsWithoutTruncatingOrCoercingValues() {
        assertEquals(Map.of("minecraft:stone", 4), TaskContract.itemCounts(
                JsonParser.parseString("{\"minecraft:stone\":4}").getAsJsonObject(), "requiredItems"));
        assertEquals(Map.of(), TaskContract.itemCounts(null, "requiredItems"));
        for (String value : new String[]{"-1", "1.5", "2147483648", "\"2\"", "true", "null", "[]"}) {
            assertThrows(IllegalArgumentException.class, () -> TaskContract.itemCounts(
                    JsonParser.parseString("{\"minecraft:stone\":" + value + "}").getAsJsonObject(), "requiredItems"));
        }
    }
}
