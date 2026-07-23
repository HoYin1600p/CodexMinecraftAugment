package com.hoyin1600p.cma.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record ScenarioDefinition(
        int schemaVersion,
        String name,
        boolean stopOnFailure,
        boolean restoreState,
        List<Step> steps,
        List<Step> cleanup
) {
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final int MAX_STEPS = 512;

    public ScenarioDefinition {
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported scenario schema version: " + schemaVersion);
        }
        if (name == null || name.isBlank() || name.length() > 120) {
            throw new IllegalArgumentException("Scenario name must contain 1-120 characters");
        }
        steps = List.copyOf(steps == null ? Collections.emptyList() : steps);
        cleanup = List.copyOf(cleanup == null ? Collections.emptyList() : cleanup);
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("Scenario must contain at least one step");
        }
        if (steps.size() + cleanup.size() > MAX_STEPS) {
            throw new IllegalArgumentException("Scenario exceeds the " + MAX_STEPS + " step limit");
        }
    }

    public static ScenarioDefinition parse(String json) {
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) {
            throw new IllegalArgumentException("Scenario root must be a JSON object");
        }
        JsonObject object = root.getAsJsonObject();
        int schemaVersion = integer(object, "schemaVersion", CURRENT_SCHEMA_VERSION);
        String name = string(object, "name", "scenario");
        boolean stopOnFailure = bool(object, "stopOnFailure", true);
        boolean restoreState = bool(object, "restoreState", true);
        List<Step> steps = parseSteps(object.getAsJsonArray("steps"), false);
        List<Step> cleanup = parseSteps(object.getAsJsonArray("cleanup"), true);
        return new ScenarioDefinition(schemaVersion, name, stopOnFailure, restoreState, steps, cleanup);
    }

    private static List<Step> parseSteps(JsonArray array, boolean cleanup) {
        if (array == null) {
            return Collections.emptyList();
        }
        List<Step> result = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            JsonElement element = array.get(index);
            if (!element.isJsonObject()) {
                throw new IllegalArgumentException("Scenario step " + index + " must be an object");
            }
            JsonObject object = element.getAsJsonObject();
            String action = string(object, "action", "");
            if (!action.matches("[a-z0-9_.-]{1,80}")) {
                throw new IllegalArgumentException("Scenario step " + index + " has an invalid action name");
            }
            JsonObject arguments = object.has("args") && object.get("args").isJsonObject()
                    ? object.getAsJsonObject("args").deepCopy()
                    : new JsonObject();
            boolean continueOnFailure = cleanup || bool(object, "continueOnFailure", false);
            String label = string(object, "label", action);
            result.add(new Step(label, action, arguments, continueOnFailure));
        }
        return Collections.unmodifiableList(result);
    }

    private static String string(JsonObject object, String key, String fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : fallback;
    }

    private static int integer(JsonObject object, String key, int fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsInt() : fallback;
    }

    private static boolean bool(JsonObject object, String key, boolean fallback) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsBoolean() : fallback;
    }

    public record Step(String label, String action, JsonObject arguments, boolean continueOnFailure) {
        public Step {
            label = label == null || label.isBlank() ? action : label;
            if (label.length() > 160) {
                label = label.substring(0, 160);
            }
        }
    }
}
