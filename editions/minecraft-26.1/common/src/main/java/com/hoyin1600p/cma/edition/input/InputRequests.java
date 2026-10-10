package com.hoyin1600p.cma.edition.input;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure validation for logical input, after the bridge's structured size/depth checks. */
public final class InputRequests {
    private InputRequests() { }

    public static Map<String, Boolean> keyStates(JsonObject keys) {
        if (keys == null) return Map.of();
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (var entry : keys.entrySet()) {
            if (entry.getKey().isBlank() || !entry.getValue().isJsonPrimitive()
                    || !entry.getValue().getAsJsonPrimitive().isBoolean()) {
                throw new IllegalArgumentException("keys must contain non-blank key names and boolean values");
            }
            result.put(entry.getKey(), entry.getValue().getAsBoolean());
        }
        return Collections.unmodifiableMap(result);
    }

    public static List<String> pulseKeys(JsonArray keys) {
        if (keys == null || keys.size() == 0 || keys.size() > 16) {
            throw new IllegalArgumentException("Pulse requires 1..16 logical keys");
        }
        List<String> result = new ArrayList<>();
        for (var key : keys) {
            if (!key.isJsonPrimitive() || !key.getAsJsonPrimitive().isString() || key.getAsString().isBlank()) {
                throw new IllegalArgumentException("Pulse keys must be non-blank logical key mapping names");
            }
            result.add(key.getAsString());
        }
        return List.copyOf(result);
    }

    public static float rotation(double value) {
        float result = (float) value;
        if (!Float.isFinite(result)) throw new IllegalArgumentException("View angles must be finite Minecraft floats");
        return result;
    }

    public static boolean pulseFinished(int elapsedTicks, int holdTicks, long elapsedNanos) {
        return elapsedTicks >= holdTicks || elapsedNanos >= 2_000_000_000L;
    }
}
