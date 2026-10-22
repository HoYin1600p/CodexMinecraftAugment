package com.hoyin1600p.cma.edition.actions;

import java.util.List;
import java.util.Set;

public record ArgumentSchema(
        String name,
        String type,
        boolean required,
        Object defaultValue,
        Double minimum,
        Double maximum,
        List<String> enumValues,
        String description
) {
    /**
     * "object" and "array" carry JSON values (bounded in size and depth by {@link Arguments}); "uuid" is a string that
     * must parse as a UUID. Same type names as the Forge line.
     */
    private static final Set<String> TYPES = Set.of("string", "integer", "number", "boolean", "object", "array", "uuid");

    public ArgumentSchema {
        if (!TYPES.contains(type)) {
            throw new IllegalArgumentException("Unsupported argument type " + type + " for " + name);
        }
        enumValues = List.copyOf(enumValues);
    }

    public static ArgumentSchema required(String name, String type, String description) {
        return new ArgumentSchema(name, type, true, null, null, null, List.of(), description);
    }

    public static ArgumentSchema optional(String name, String type, Object defaultValue, String description) {
        return new ArgumentSchema(name, type, false, defaultValue, null, null, List.of(), description);
    }

    public ArgumentSchema range(double minimumValue, double maximumValue) {
        return new ArgumentSchema(name, type, required, defaultValue, minimumValue, maximumValue, enumValues, description);
    }

    public ArgumentSchema atLeast(double minimumValue) {
        return new ArgumentSchema(name, type, required, defaultValue, minimumValue, null, enumValues, description);
    }

    public ArgumentSchema oneOf(String... values) {
        return new ArgumentSchema(name, type, required, defaultValue, minimum, maximum, List.of(values), description);
    }
}
