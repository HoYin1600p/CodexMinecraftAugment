package com.hoyin1600p.cma.edition.plan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public record PlanDefinition(
        int schemaVersion,
        String name,
        JsonObject variables,
        Defaults defaults,
        List<Step> steps,
        List<Step> cleanup
) {
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final int MAX_STEPS = 512;

    public PlanDefinition {
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported plan schema version: " + schemaVersion);
        }
        if (name == null || name.isBlank() || name.length() > 120) {
            throw new IllegalArgumentException("Plan name must contain 1-120 characters");
        }
        variables = variables == null ? new JsonObject() : variables.deepCopy();
        defaults = defaults == null ? Defaults.standard() : defaults;
        steps = List.copyOf(steps == null ? Collections.emptyList() : steps);
        cleanup = List.copyOf(cleanup == null ? Collections.emptyList() : cleanup);
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("Plan must contain at least one step");
        }
        if (steps.size() + cleanup.size() > MAX_STEPS) {
            throw new IllegalArgumentException("Plan exceeds the " + MAX_STEPS + " step limit");
        }
        Set<String> ids = new HashSet<>();
        for (Step step : steps) {
            if (!ids.add(step.id())) {
                throw new IllegalArgumentException("Duplicate plan step id: " + step.id());
            }
        }
        for (Step step : cleanup) {
            if (!ids.add(step.id())) {
                throw new IllegalArgumentException("Duplicate plan step id: " + step.id());
            }
        }
    }

    public static PlanDefinition parse(String json) {
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) {
            throw new IllegalArgumentException("Plan root must be a JSON object");
        }
        return parse(root.getAsJsonObject());
    }

    public static PlanDefinition parse(JsonObject object) {
        requireObjects(object, "variables", "defaults");
        for (String key : List.of("steps", "cleanup")) {
            if (object.has(key) && !object.get(key).isJsonArray()) {
                throw new IllegalArgumentException(key + " must be an array");
            }
        }
        rejectUnknown(object, Set.of("schemaVersion", "name", "description", "variables", "defaults", "steps", "cleanup"),
                "Plan");
        int version = integer(object, "schemaVersion", CURRENT_SCHEMA_VERSION);
        String name = string(object, "name", "plan");
        JsonObject variables = object.has("variables") && object.get("variables").isJsonObject()
                ? object.getAsJsonObject("variables") : new JsonObject();
        Defaults defaults = Defaults.parse(object.has("defaults") && object.get("defaults").isJsonObject()
                ? object.getAsJsonObject("defaults") : new JsonObject());
        return new PlanDefinition(
                version,
                name,
                variables,
                defaults,
                parseSteps(object.getAsJsonArray("steps"), defaults, false),
                parseSteps(object.getAsJsonArray("cleanup"), defaults, true)
        );
    }

    private static List<Step> parseSteps(JsonArray array, Defaults defaults, boolean cleanup) {
        if (array == null) {
            return Collections.emptyList();
        }
        List<Step> result = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            JsonElement element = array.get(index);
            if (!element.isJsonObject()) {
                throw new IllegalArgumentException("Plan step " + index + " must be an object");
            }
            JsonObject object = element.getAsJsonObject();
            requireObjects(object, "arguments", "args", "retry", "monitor", "verify", "when", "save");
            rejectUnknown(object, Set.of("id", "label", "action", "arguments", "args", "retry", "monitor",
                    "verify", "when", "save", "onFailure"), "Plan step " + index);
            if (object.has("arguments") && object.has("args")) {
                throw new IllegalArgumentException("Plan step " + index + " cannot contain both arguments and args");
            }
            String action = string(object, "action", "").toLowerCase(Locale.ROOT);
            if (!action.matches("[a-z0-9_.-]{1,80}")) {
                throw new IllegalArgumentException("Plan step " + index + " has an invalid action name");
            }
            String id = string(object, "id", (cleanup ? "cleanup-" : "step-") + (index + 1));
            if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                throw new IllegalArgumentException("Plan step " + index + " has an invalid id");
            }
            JsonObject arguments = object.has("arguments") && object.get("arguments").isJsonObject()
                    ? object.getAsJsonObject("arguments").deepCopy()
                    : object.has("args") && object.get("args").isJsonObject()
                    ? object.getAsJsonObject("args").deepCopy() : new JsonObject();
            Retry retry = Retry.parse(object.has("retry") && object.get("retry").isJsonObject()
                    ? object.getAsJsonObject("retry") : new JsonObject(), defaults);
            Monitor monitor = Monitor.parse(object.has("monitor") && object.get("monitor").isJsonObject()
                    ? object.getAsJsonObject("monitor") : new JsonObject(), defaults);
            JsonObject verify = object.has("verify") && object.get("verify").isJsonObject()
                    ? object.getAsJsonObject("verify").deepCopy() : new JsonObject();
            JsonObject when = object.has("when") && object.get("when").isJsonObject()
                    ? object.getAsJsonObject("when").deepCopy() : new JsonObject();
            JsonObject save = object.has("save") && object.get("save").isJsonObject()
                    ? object.getAsJsonObject("save").deepCopy() : new JsonObject();
            String onFailure = string(object, "onFailure", cleanup ? "continue" : "attention").toLowerCase(Locale.ROOT);
            if (!Set.of("stop", "continue", "attention").contains(onFailure)) {
                throw new IllegalArgumentException("Plan step " + id + " has invalid onFailure");
            }
            result.add(new Step(
                    id,
                    bounded(string(object, "label", action), 160),
                    action,
                    arguments,
                    retry,
                    monitor,
                    verify,
                    when,
                    save,
                    onFailure,
                    cleanup
            ));
        }
        return Collections.unmodifiableList(result);
    }

    public record Defaults(int timeoutTicks, int heartbeatTicks, int noProgressTicks,
                           int maxAttempts, int retryDelayTicks) {
        private static Defaults standard() {
            return new Defaults(1200, 20, 0, 1, 20);
        }

        private static Defaults parse(JsonObject object) {
            rejectUnknown(object, Set.of("timeoutTicks", "heartbeatTicks", "noProgressTicks", "maxAttempts",
                    "retryDelayTicks", "retryDelayMillis"), "Plan defaults");
            int timeoutTicks = ranged(object, "timeoutTicks", 1200, 1, 72000);
            int heartbeatTicks = ranged(object, "heartbeatTicks", 20, 1, 1200);
            int noProgressTicks = ranged(object, "noProgressTicks", 0, 0, 72000);
            int maxAttempts = ranged(object, "maxAttempts", 1, 1, 10);
            int retryDelayTicks = object.has("retryDelayMillis")
                    ? millisToTicks(integer(object, "retryDelayMillis", 1000))
                    : ranged(object, "retryDelayTicks", 20, 0, 1200);
            return new Defaults(timeoutTicks, heartbeatTicks, noProgressTicks, maxAttempts, retryDelayTicks);
        }
    }

    public record Retry(int maxAttempts, int delayTicks, boolean allowMutating) {
        private static Retry parse(JsonObject object, Defaults defaults) {
            rejectUnknown(object, Set.of("maxAttempts", "delayTicks", "delayMillis", "allowMutating"),
                    "Plan retry");
            int attempts = ranged(object, "maxAttempts", defaults.maxAttempts(), 1, 10);
            int delay = object.has("delayMillis")
                    ? millisToTicks(integer(object, "delayMillis", 0))
                    : ranged(object, "delayTicks", defaults.retryDelayTicks(), 0, 1200);
            return new Retry(attempts, delay, bool(object, "allowMutating", false));
        }
    }

    public record Monitor(int deadlineTicks, int heartbeatTicks, int noProgressTicks) {
        private static Monitor parse(JsonObject object, Defaults defaults) {
            rejectUnknown(object, Set.of("deadlineTicks", "heartbeatTicks", "noProgressTicks"),
                    "Plan monitor");
            return new Monitor(
                    ranged(object, "deadlineTicks", defaults.timeoutTicks(), 1, 72000),
                    ranged(object, "heartbeatTicks", defaults.heartbeatTicks(), 1, 1200),
                    ranged(object, "noProgressTicks", defaults.noProgressTicks(), 0, 72000)
            );
        }
    }

    public record Step(String id, String label, String action, JsonObject arguments,
                       Retry retry, Monitor monitor, JsonObject verify, JsonObject when,
                       JsonObject save, String onFailure, boolean cleanup) {
    }

    private static String string(JsonObject object, String key, String fallback) {
        if (!object.has(key)) return fallback;
        if (!object.get(key).isJsonPrimitive() || !object.getAsJsonPrimitive(key).isString()) {
            throw new IllegalArgumentException(key + " must be a string");
        }
        return object.get(key).getAsString();
    }

    private static int integer(JsonObject object, String key, int fallback) {
        if (!object.has(key)) return fallback;
        try {
            if (!object.get(key).isJsonPrimitive() || !object.getAsJsonPrimitive(key).isNumber()) {
                throw new IllegalArgumentException();
            }
            return object.get(key).getAsBigDecimal().intValueExact();
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException(key + " must be an integer", exception);
        }
    }

    private static boolean bool(JsonObject object, String key, boolean fallback) {
        if (!object.has(key)) return fallback;
        if (!object.get(key).isJsonPrimitive() || !object.getAsJsonPrimitive(key).isBoolean()) {
            throw new IllegalArgumentException(key + " must be a boolean");
        }
        return object.get(key).getAsBoolean();
    }

    private static void requireObjects(JsonObject object, String... keys) {
        for (String key : keys) {
            if (object.has(key) && !object.get(key).isJsonObject()) {
                throw new IllegalArgumentException(key + " must be an object");
            }
        }
    }

    private static int ranged(JsonObject object, String key, int fallback, int minimum, int maximum) {
        int value = integer(object, key, fallback);
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum);
        }
        return value;
    }

    private static String bounded(String value, int maximum) {
        return value.length() <= maximum ? value : value.substring(0, maximum);
    }

    private static int millisToTicks(int milliseconds) {
        if (milliseconds < 0 || milliseconds > 60000) {
            throw new IllegalArgumentException("Retry delay milliseconds must be between 0 and 60000");
        }
        return (milliseconds + 49) / 50;
    }

    private static void rejectUnknown(JsonObject object, Set<String> allowed, String context) {
        for (String key : object.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException(context + " contains unknown property: " + key);
            }
        }
    }
}
