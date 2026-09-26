package com.hoyin1600p.cma.transport;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Enforces the published action schema: unknown argument names, wrong JSON types, out-of-range numbers and
 * unlisted enum values are rejected instead of being silently ignored or coerced. Absent optional arguments with a
 * published default receive it, so the schema is the single source of defaults.
 */
public final class ActionArgumentValidator {
    private static final Gson GSON = new Gson();

    private ActionArgumentValidator() {
    }

    public static JsonObject validate(BridgeActionSchemas.ActionSchema schema, JsonObject arguments) {
        JsonObject supplied = arguments == null ? new JsonObject() : arguments;
        Map<String, BridgeActionSchemas.ArgumentSchema> declared = schema.arguments().stream()
                .collect(Collectors.toMap(BridgeActionSchemas.ArgumentSchema::name, argument -> argument));
        for (String name : supplied.keySet()) {
            if (!declared.containsKey(name)) {
                throw new IllegalArgumentException("Unknown argument '" + name + "' for " + schema.name()
                        + (declared.isEmpty() ? "; it takes no arguments" : "; accepted: "
                        + String.join(", ", declared.keySet().stream().sorted().toList())));
            }
        }
        JsonObject result = supplied.deepCopy();
        for (BridgeActionSchemas.ArgumentSchema argument : schema.arguments()) {
            JsonElement value = supplied.get(argument.name());
            if (value == null || value.isJsonNull()) {
                if (argument.required()) {
                    throw new IllegalArgumentException("Missing required argument '" + argument.name() + "' for "
                            + schema.name());
                }
                if (argument.defaultValue() != null) {
                    result.add(argument.name(), GSON.toJsonTree(argument.defaultValue()));
                }
                continue;
            }
            String problem = check(argument, value);
            if (problem != null) {
                throw new IllegalArgumentException("Argument '" + argument.name() + "' for " + schema.name() + " "
                        + problem);
            }
        }
        return result;
    }

    private static String check(BridgeActionSchemas.ArgumentSchema argument, JsonElement value) {
        switch (argument.type()) {
            case "integer" -> {
                BigDecimal number = number(value);
                if (number == null || number.stripTrailingZeros().scale() > 0) {
                    return "must be an integer";
                }
                return range(argument, number);
            }
            case "number" -> {
                BigDecimal number = number(value);
                return number == null ? "must be a number" : range(argument, number);
            }
            case "boolean" -> {
                return value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() ? null : "must be true or false";
            }
            case "string" -> {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                    return "must be a string";
                }
                if (!argument.enumValues().isEmpty() && argument.enumValues().stream()
                        .noneMatch(option -> option.equalsIgnoreCase(value.getAsString()))) {
                    return "must be one of " + argument.enumValues();
                }
                return null;
            }
            case "uuid" -> {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                    return "must be a UUID string";
                }
                try {
                    UUID.fromString(value.getAsString());
                    return null;
                } catch (IllegalArgumentException exception) {
                    return "must be a UUID string";
                }
            }
            case "object" -> {
                return value.isJsonObject() ? null : "must be a JSON object";
            }
            case "array" -> {
                return value.isJsonArray() ? null : "must be a JSON array";
            }
            default -> {
                return null;
            }
        }
    }

    private static BigDecimal number(JsonElement value) {
        if (!value.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        return primitive.isNumber() ? primitive.getAsBigDecimal() : null;
    }

    private static String range(BridgeActionSchemas.ArgumentSchema argument, BigDecimal number) {
        if (argument.minimum() != null && number.compareTo(BigDecimal.valueOf(argument.minimum())) < 0) {
            return "must be at least " + format(argument.minimum());
        }
        if (argument.maximum() != null && number.compareTo(BigDecimal.valueOf(argument.maximum())) > 0) {
            return "must be at most " + format(argument.maximum());
        }
        return null;
    }

    private static String format(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : String.format(Locale.ROOT, "%s", value);
    }
}
