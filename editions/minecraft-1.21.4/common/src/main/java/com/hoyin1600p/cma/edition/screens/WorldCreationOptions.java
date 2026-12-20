package com.hoyin1600p.cma.edition.screens;

import java.util.List;
import java.util.Locale;

/** Singleplayer creation options for the game modes exposed by the 1.21.1 creation screen. */
public record WorldCreationOptions(String name, String gameMode, boolean cheats, String worldType,
                                   String seed, boolean generateStructures) {
    public static final List<String> GAME_MODES = List.of("survival", "creative", "hardcore");
    public static final List<String> WORLD_TYPES = List.of("default", "flat", "large_biomes", "amplified", "debug");

    public static WorldCreationOptions parse(String name, String gameMode, Boolean cheats, String worldType,
                                             String seed, Boolean structures) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 128) {
            throw new IllegalArgumentException("World name must contain 1..128 characters");
        }
        String mode = normalize(gameMode, "creative");
        String type = normalize(worldType, "flat");
        if (!GAME_MODES.contains(mode)) throw new IllegalArgumentException("gameMode must be one of " + GAME_MODES);
        if (!WORLD_TYPES.contains(type)) throw new IllegalArgumentException("worldType must be one of " + WORLD_TYPES);
        return new WorldCreationOptions(trimmed, mode, !mode.equals("hardcore") && (cheats == null || cheats), type,
                seed == null ? "" : seed.trim(), structures == null ? !List.of("flat", "debug").contains(type) : structures);
    }

    private static String normalize(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toLowerCase(Locale.ROOT);
    }
}
