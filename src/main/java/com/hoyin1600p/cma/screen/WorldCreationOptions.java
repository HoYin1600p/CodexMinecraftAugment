package com.hoyin1600p.cma.screen;

import java.util.List;
import java.util.Locale;

/** Validated arguments of {@code screen.create_world}; free of Minecraft types so they can be unit tested. */
public record WorldCreationOptions(
        String name,
        String gameMode,
        boolean cheats,
        String worldType,
        String seed,
        boolean generateStructures
) {
    public static final List<String> GAME_MODES = List.of("survival", "creative", "adventure", "spectator");
    public static final List<String> WORLD_TYPES = List.of("default", "flat", "large_biomes", "amplified", "debug");
    public static final int MAX_NAME_LENGTH = 128;

    /**
     * @param generateStructures null selects the default: off for flat and debug worlds (nothing generates there),
     *                           on for every other type, as in the vanilla Create World screen.
     */
    public static WorldCreationOptions parse(String name, String gameMode, Boolean cheats, String worldType,
                                             String seed, Boolean generateStructures) {
        String trimmedName = name == null ? "" : name.trim();
        if (trimmedName.isEmpty()) {
            throw new IllegalArgumentException("World name is required");
        }
        if (trimmedName.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("World name is longer than " + MAX_NAME_LENGTH + " characters");
        }
        String mode = normalize(gameMode, "creative");
        if (!GAME_MODES.contains(mode)) {
            throw new IllegalArgumentException("gameMode must be one of " + GAME_MODES + ", found '" + gameMode + "'");
        }
        String type = normalize(worldType, "flat");
        if (!WORLD_TYPES.contains(type)) {
            throw new IllegalArgumentException("worldType must be one of " + WORLD_TYPES + ", found '" + worldType + "'");
        }
        boolean structures = generateStructures != null ? generateStructures : !(type.equals("flat") || type.equals("debug"));
        return new WorldCreationOptions(trimmedName, mode, cheats == null || cheats, type,
                seed == null ? "" : seed.trim(), structures);
    }

    private static String normalize(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toLowerCase(Locale.ROOT);
    }
}
