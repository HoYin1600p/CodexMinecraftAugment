package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Schema-validated action arguments: unknown names, wrong types, ranges and enums are rejected up front. */
public final class Arguments {
    private static final int MAX_STRING_LENGTH = 4096;

    private final ActionSchema schema;
    private final Map<String, JsonPrimitive> values;

    private Arguments(ActionSchema schema, Map<String, JsonPrimitive> values) {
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

        Map<String, JsonPrimitive> values = new LinkedHashMap<>();
        for (ArgumentSchema argument : declared.values()) {
            JsonElement value = arguments.get(argument.name());
            if (value == null || value.isJsonNull()) {
                if (argument.required()) {
                    throw new IllegalArgumentException(schema.name() + " requires argument " + argument.name());
                }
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

    private JsonPrimitive requirePresent(String name) {
        JsonPrimitive value = valueOrDefault(name);
        if (value == null) {
            throw new IllegalArgumentException(schema.name() + " has no value or default for " + name);
        }
        return value;
    }

    private JsonPrimitive valueOrDefault(String name) {
        ArgumentSchema argument = declared(name);
        JsonPrimitive value = values.get(name);
        if (value != null) {
            return value;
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

    private static void checkType(ArgumentSchema argument, JsonPrimitive value) {
        boolean valid = switch (argument.type()) {
            case "string" -> value.isString() && value.getAsString().length() <= MAX_STRING_LENGTH;
            case "boolean" -> value.isBoolean();
            case "number" -> value.isNumber() && Double.isFinite(value.getAsDouble());
            case "integer" -> value.isNumber() && isWholeInt(value.getAsDouble());
            default -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException(argument.name() + " must be a " + argument.type()
                    + (argument.type().equals("string") ? " of at most " + MAX_STRING_LENGTH + " characters" : ""));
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
