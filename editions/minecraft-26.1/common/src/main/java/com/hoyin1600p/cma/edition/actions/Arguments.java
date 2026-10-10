package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Schema-validated action arguments: unknown names, wrong types, ranges and enums are rejected up front. */
public final class Arguments {
    private static final int MAX_STRING_LENGTH = 4096;
    /** Bounds for "object" and "array" arguments (serialized UTF-8 size and nesting depth). */
    static final int MAX_STRUCTURED_BYTES = 16 * 1024;
    static final int MAX_STRUCTURED_DEPTH = 8;

    private final ActionSchema schema;
    private final Map<String, JsonElement> values;

    private Arguments(ActionSchema schema, Map<String, JsonElement> values) {
        this.schema = schema;
        this.values = values;
    }

    public static Arguments validate(ActionSchema schema, JsonObject arguments) {
        Map<String, ArgumentSchema> declared = new LinkedHashMap<>();
        for (ArgumentSchema argument : schema.arguments()) {
            declared.put(argument.name(), argument);
        }
        Set<String> unknown = new LinkedHashSet<>(arguments.keySet());
        unknown.removeAll(declared.keySet());
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(schema.name() + " does not accept arguments " + unknown);
        }

        Map<String, JsonElement> values = new LinkedHashMap<>();
        for (ArgumentSchema argument : declared.values()) {
            JsonElement value = arguments.get(argument.name());
            if (value == null || value.isJsonNull()) {
                if (argument.required()) {
                    throw new IllegalArgumentException(schema.name() + " requires argument " + argument.name());
                }
                continue;
            }
            if (argument.type().equals("object") || argument.type().equals("array")) {
                checkStructured(argument, value);
                values.put(argument.name(), value.deepCopy());
                continue;
            }
            if (!value.isJsonPrimitive()) {
                throw new IllegalArgumentException(argument.name() + " must be a " + argument.type());
            }
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            checkType(argument, primitive);
            checkRange(argument, primitive);
            checkEnum(argument, primitive);
            values.put(argument.name(), primitive);
        }
        return new Arguments(schema, values);
    }

    public boolean has(String name) {
        declared(name);
        return values.containsKey(name);
    }

    public String string(String name) {
        JsonPrimitive value = valueOrDefault(name);
        return value == null ? null : value.getAsString();
    }

    public int integer(String name) {
        JsonPrimitive value = requirePresent(name);
        return value.getAsInt();
    }

    public double number(String name) {
        JsonPrimitive value = requirePresent(name);
        return value.getAsDouble();
    }

    public boolean bool(String name) {
        JsonPrimitive value = requirePresent(name);
        return value.getAsBoolean();
    }

    /** A "uuid" argument, or null when it was not given and has no default. */
    public java.util.UUID uuid(String name) {
        ArgumentSchema argument = declared(name);
        if (!argument.type().equals("uuid")) {
            throw new IllegalStateException(schema.name() + " reads " + name + " as uuid but declares " + argument.type());
        }
        JsonPrimitive value = valueOrDefault(name);
        return value == null ? null : java.util.UUID.fromString(value.getAsString());
    }

    /** A copy of an "object" argument, or null when it was not given. */
    public JsonObject object(String name) {
        JsonElement value = structured(name, "object");
        return value == null ? null : value.getAsJsonObject().deepCopy();
    }

    /** A copy of an "array" argument, or null when it was not given. */
    public JsonArray array(String name) {
        JsonElement value = structured(name, "array");
        return value == null ? null : value.getAsJsonArray().deepCopy();
    }

    private JsonElement structured(String name, String type) {
        ArgumentSchema argument = declared(name);
        if (!argument.type().equals(type)) {
            throw new IllegalStateException(schema.name() + " reads " + name + " as " + type + " but declares " + argument.type());
        }
        return values.get(name);
    }

    private JsonPrimitive requirePresent(String name) {
        JsonPrimitive value = valueOrDefault(name);
        if (value == null) {
            throw new IllegalArgumentException(schema.name() + " has no value or default for " + name);
        }
        return value;
    }

    private JsonPrimitive valueOrDefault(String name) {
        ArgumentSchema argument = declared(name);
        JsonElement value = values.get(name);
        if (value != null) {
            if (!value.isJsonPrimitive()) {
                throw new IllegalStateException(schema.name() + " reads structured argument " + name + " as a primitive");
            }
            return value.getAsJsonPrimitive();
        }
        Object fallback = argument.defaultValue();
        if (fallback == null) {
            return null;
        }
        if (fallback instanceof Boolean booleanValue) {
            return new JsonPrimitive(booleanValue);
        }
        if (fallback instanceof Number numberValue) {
            return new JsonPrimitive(numberValue);
        }
        return new JsonPrimitive(fallback.toString());
    }

    private ArgumentSchema declared(String name) {
        for (ArgumentSchema argument : schema.arguments()) {
            if (argument.name().equals(name)) {
                return argument;
            }
        }
        throw new IllegalStateException(schema.name() + " reads undeclared argument " + name);
    }

    private static void checkStructured(ArgumentSchema argument, JsonElement value) {
        boolean shapeOk = argument.type().equals("object") ? value.isJsonObject() : value.isJsonArray();
        if (!shapeOk) {
            throw new IllegalArgumentException(argument.name() + " must be a JSON " + argument.type());
        }
        if (depth(value) > MAX_STRUCTURED_DEPTH) {
            throw new IllegalArgumentException(argument.name() + " is nested deeper than " + MAX_STRUCTURED_DEPTH + " levels");
        }
        if (value.toString().getBytes(StandardCharsets.UTF_8).length > MAX_STRUCTURED_BYTES) {
            throw new IllegalArgumentException(argument.name() + " is larger than " + MAX_STRUCTURED_BYTES + " bytes");
        }
    }

    private static int depth(JsonElement value) {
        if (value.isJsonObject()) {
            int deepest = 0;
            for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
                deepest = Math.max(deepest, depth(entry.getValue()));
            }
            return deepest + 1;
        }
        if (value.isJsonArray()) {
            int deepest = 0;
            for (JsonElement element : value.getAsJsonArray()) {
                deepest = Math.max(deepest, depth(element));
            }
            return deepest + 1;
        }
        return 0;
    }

    private static void checkType(ArgumentSchema argument, JsonPrimitive value) {
        boolean valid = switch (argument.type()) {
            case "string" -> value.isString() && value.getAsString().length() <= MAX_STRING_LENGTH;
            case "boolean" -> value.isBoolean();
            case "number" -> value.isNumber() && Double.isFinite(value.getAsDouble());
            case "integer" -> value.isNumber() && isWholeInt(value.getAsDouble());
            case "uuid" -> value.isString() && isUuid(value.getAsString());
            default -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException(argument.name() + " must be a " + argument.type()
                    + (argument.type().equals("string") ? " of at most " + MAX_STRING_LENGTH + " characters" : ""));
        }
    }

    private static boolean isUuid(String text) {
        if (text.length() != 36) {
            return false;
        }
        try {
            return java.util.UUID.fromString(text).toString().equalsIgnoreCase(text);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static boolean isWholeInt(double value) {
        return Double.isFinite(value) && value == Math.rint(value)
                && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
    }

    private static void checkRange(ArgumentSchema argument, JsonPrimitive value) {
        if (!value.isNumber()) {
            return;
        }
        double number = value.getAsDouble();
        if (argument.minimum() != null && number < argument.minimum()) {
            throw new IllegalArgumentException(argument.name() + " must be at least " + argument.minimum());
        }
        if (argument.maximum() != null && number > argument.maximum()) {
            throw new IllegalArgumentException(argument.name() + " must be at most " + argument.maximum());
        }
    }

    private static void checkEnum(ArgumentSchema argument, JsonPrimitive value) {
        if (!argument.enumValues().isEmpty() && !argument.enumValues().contains(value.getAsString())) {
            throw new IllegalArgumentException(argument.name() + " must be one of " + argument.enumValues());
        }
    }
}
