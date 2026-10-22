package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParticleCensusTest {
    private static final List<ParticleCensus.Sample> SAMPLES = List.of(
            new ParticleCensus.Sample("minecraft:flame", 1, 2, 3, 1.0F, 0.5F, 0.0F, 4),
            new ParticleCensus.Sample("minecraft:flame", 2, 2, 3, 1.0F, 0.5F, 0.0F, 5),
            new ParticleCensus.Sample("minecraft:smoke", 10, 2, 3, 0.2F, 0.2F, 0.2F, 1),
            new ParticleCensus.Sample("minecraft:end_rod", -1, 0, 0, 1.0F, 1.0F, 1.0F, 0));

    @Test
    void argumentsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> ParticleCensus.query(null, 1.0, null, null, 3.0, null));
        assertThrows(IllegalArgumentException.class, () -> ParticleCensus.query(null, 1.0, 2.0, 3.0, null, null));
        assertThrows(IllegalArgumentException.class, () -> ParticleCensus.query(null, null, null, null, -1.0, null));
        assertThrows(IllegalArgumentException.class, () -> ParticleCensus.query(null, null, null, null, null, 1001));
        assertEquals("minecraft:flame", ParticleCensus.query("Flame", null, null, null, null, null).type());
        assertNull(ParticleCensus.query("*", null, null, null, null, null).type());
        assertEquals(ParticleCensus.DEFAULT_LIMIT, ParticleCensus.query(null, null, null, null, null, null).limit());
    }

    @Test
    @SuppressWarnings("unchecked")
    void censusCountsTypesColoursAndBox() {
        Map<String, Object> all = ParticleCensus.census(ParticleCensus.query(null, null, null, null, null, null), SAMPLES, 0, 0, 0);
        assertEquals(4, all.get("count"));
        Map<String, Object> byType = (Map<String, Object>) all.get("byType");
        assertEquals("minecraft:flame", byType.keySet().iterator().next());
        assertEquals(2, byType.get("minecraft:flame"));
        List<Map<String, Object>> colors = (List<Map<String, Object>>) all.get("colors");
        assertEquals(3, colors.size());
        assertEquals(2, colors.get(0).get("count"));
        assertEquals("#ff8000", colors.get(0).get("hex"));
        Map<String, Object> bbox = (Map<String, Object>) all.get("bbox");
        assertEquals(-1.0, ((Map<String, Object>) bbox.get("min")).get("x"));
        assertEquals(10.0, ((Map<String, Object>) bbox.get("max")).get("x"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void radiusTypeAndLimitFilter() {
        ParticleCensus.Query near = ParticleCensus.query("minecraft:flame", 1.0, 2.0, 3.0, 0.5, 1);
        Map<String, Object> data = ParticleCensus.census(near, SAMPLES, 0, 0, 0);
        assertEquals(1, data.get("count"));
        assertEquals(4, data.get("engineTotal"));
        assertEquals(1, ((List<Object>) data.get("particles")).size());

        Map<String, Object> capped = ParticleCensus.census(ParticleCensus.query("flame", null, null, null, 2.0, 1), SAMPLES, 1.5, 2, 3);
        assertEquals(2, capped.get("count"));
        assertEquals(true, capped.get("truncated"));

        Map<String, Object> none = ParticleCensus.census(ParticleCensus.query("heart", null, null, null, null, null), SAMPLES, 0, 0, 0);
        assertEquals(0, none.get("count"));
        assertNull(none.get("bbox"));
        assertTrue(((List<?>) none.get("colors")).isEmpty());
    }
}
