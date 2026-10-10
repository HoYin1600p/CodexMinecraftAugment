package com.hoyin1600p.cma.edition.task;

import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

public record TaskContract(String name, String expectedGameMode, String expectedDimension,
                           boolean requireAlive, boolean requireNoScreen, boolean requireSurvivalDrops,
                           double minimumHealth, int minimumFood, double maximumDistanceFromStart,
                           Map<String, Integer> requiredItems, Map<String, Integer> completionItems,
                           Map<String, Integer> completionDeltas) {
    public TaskContract {
        name = name == null || name.isBlank() ? "unnamed" : name;
        expectedGameMode = expectedGameMode == null ? "" : expectedGameMode;
        expectedDimension = expectedDimension == null ? "" : expectedDimension;
        requiredItems = checkedCounts(requiredItems);
        completionItems = checkedCounts(completionItems);
        completionDeltas = checkedCounts(completionDeltas);
        if (!Double.isFinite(minimumHealth) || !Double.isFinite(maximumDistanceFromStart)
                || minimumHealth < 0 || minimumFood < 0 || maximumDistanceFromStart < 0) {
            throw new IllegalArgumentException("Task contract thresholds must be finite and nonnegative");
        }
    }

    public static Map<String, Integer> itemCounts(JsonObject object, String argument) {
        if (object == null) {
            return Map.of();
        }
        Map<String, Integer> result = new LinkedHashMap<>();
        for (var entry : object.entrySet()) {
            var value = entry.getValue();
            if (entry.getKey().isBlank() || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException(argument + " must contain item IDs and nonnegative integer counts");
            }
            try {
                int count = value.getAsBigDecimal().intValueExact();
                if (count < 0) {
                    throw new IllegalArgumentException(argument + " counts cannot be negative");
                }
                result.put(entry.getKey(), count);
            } catch (ArithmeticException | NumberFormatException exception) {
                throw new IllegalArgumentException(argument + " counts must be integers between 0 and " + Integer.MAX_VALUE);
            }
        }
        return Map.copyOf(result);
    }

    private static Map<String, Integer> checkedCounts(Map<String, Integer> counts) {
        if (counts == null) {
            return Map.of();
        }
        for (var entry : counts.entrySet()) {
            if (entry.getKey().isBlank() || entry.getValue() == null || entry.getValue() < 0) {
                throw new IllegalArgumentException("Task item counts must have nonblank IDs and nonnegative counts");
            }
        }
        return Map.copyOf(counts);
    }
}
