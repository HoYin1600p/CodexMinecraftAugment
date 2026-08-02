package com.hoyin1600p.cma.task;

import java.util.Map;

public record TaskContract(
        String name,
        String expectedGameMode,
        String expectedDimension,
        boolean requireAlive,
        boolean requireNoScreen,
        boolean requireSurvivalDrops,
        double minimumHealth,
        int minimumFood,
        double maximumDistanceFromStart,
        Map<String, Integer> requiredItems,
        Map<String, Integer> completionItems,
        Map<String, Integer> completionDeltas
) {
    public TaskContract {
        name = name == null || name.isBlank() ? "unnamed" : name;
        expectedGameMode = expectedGameMode == null ? "" : expectedGameMode;
        expectedDimension = expectedDimension == null ? "" : expectedDimension;
        requiredItems = requiredItems == null ? Map.of() : Map.copyOf(requiredItems);
        completionItems = completionItems == null ? Map.of() : Map.copyOf(completionItems);
        completionDeltas = completionDeltas == null ? Map.of() : Map.copyOf(completionDeltas);
        if (minimumHealth < 0.0D || minimumFood < 0 || maximumDistanceFromStart < 0.0D) {
            throw new IllegalArgumentException("Task contract thresholds cannot be negative");
        }
    }
}
