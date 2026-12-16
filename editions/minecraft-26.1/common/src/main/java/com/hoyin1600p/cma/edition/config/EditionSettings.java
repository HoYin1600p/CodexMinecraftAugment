package com.hoyin1600p.cma.edition.config;

import com.hoyin1600p.cma.baritone.BaritonePolicy;
import com.hoyin1600p.cma.transport.BridgeSettings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads the subset of the Forge edition's {@code config/cma/cma-client.toml} that this edition honours,
 * so one instance-local file keeps the same meaning in both editions.
 */
public record EditionSettings(
        boolean bridgeEnabled,
        boolean autoArmOnStart,
        BridgeSettings bridge,
        boolean auditLogEnabled,
        int resultHistoryLimit,
        int maxActionTicks,
        BaritonePolicy baritone
) {
    public EditionSettings {
        baritone = baritone == null ? BaritonePolicy.defaults() : baritone;
    }

    public static final String FILE_NAME = "cma-client.toml";

    private static final Set<String> BOOLEAN_KEYS = Set.of(
            "bridge.enabled", "bridge.autoArmOnStart", "bridge.allowMultiplayerControl",
            "bridge.suppressMouseGrab", "control.auditLogEnabled",
            "baritone.enabled", "baritone.allowBreak", "baritone.allowPlace",
            "baritone.allowInventory", "baritone.allowWaterBucketFall", "baritone.allowPortals",
            "baritone.chatCommands", "baritone.renderPath", "baritone.renderGoal"
    );
    private static final Map<String, int[]> INTEGER_KEYS = Map.ofEntries(
            Map.entry("bridge.port", new int[]{1024, 65535}),
            Map.entry("bridge.maxRequestBytes", new int[]{1024, 1_048_576}),
            Map.entry("bridge.maxQueueDepth", new int[]{1, 4096}),
            Map.entry("bridge.requestsPerMinute", new int[]{10, 10000}),
            Map.entry("bridge.maxTimeoutTicks", new int[]{20, 1_728_000}),
            Map.entry("bridge.eventHistoryLimit", new int[]{64, 65536}),
            Map.entry("bridge.maxEventWaitMillis", new int[]{100, 60000}),
            Map.entry("bridge.maxArtifactBytes", new int[]{1_048_576, 536_870_912}),
            Map.entry("control.resultHistoryLimit", new int[]{16, 4096}),
            Map.entry("control.maxActionTicks", new int[]{20, 1_728_000}),
            Map.entry("baritone.navigationTimeoutTicks", new int[]{
                    BaritonePolicy.MIN_NAVIGATION_TIMEOUT_TICKS,
                    BaritonePolicy.MAX_NAVIGATION_TIMEOUT_TICKS
            })
    );

    private static final String DEFAULT_FILE = String.join("\n", List.of(
            "# Codex Minecraft Augment (Fabric 26.1 edition).",
            "# Keys and meanings match the Forge edition's cma-client.toml; unknown keys are ignored.",
            "",
            "[control]",
            "\t# Write completed control requests to CMA's external per-instance runtime directory.",
            "\tauditLogEnabled = true",
            "\t# Number of request results retained in memory.",
            "\tresultHistoryLimit = 256",
            "\t# Global safety timeout for one action. 144000 ticks is two hours at 20 TPS.",
            "\tmaxActionTicks = 144000",
            "",
            "[bridge]",
            "\t# Start the authenticated loopback bridge during client setup. Disabled by default.",
            "\tenabled = false",
            "\t# Arm the bridge automatically when it starts. Enable only in isolated automation instances.",
            "\tautoArmOnStart = false",
            "\t# IPv4 loopback TCP port used by the bridge.",
            "\tport = 47653",
            "\tmaxRequestBytes = 65536",
            "\tmaxQueueDepth = 128",
            "\trequestsPerMinute = 240",
            "\tmaxTimeoutTicks = 144000",
            "\teventHistoryLimit = 2048",
            "\tmaxEventWaitMillis = 25000",
            "\tmaxArtifactBytes = 67108864",
            "\t# Allow armed bridge actions to mutate the client while connected to multiplayer.",
            "\tallowMultiplayerControl = false",
            "\t# Suppress native mouse grab and cursor warping so hidden or background test clients never bind the OS mouse cursor.",
            "\tsuppressMouseGrab = false",
            "",
            "[baritone]",
            "\t# Allow CMA actions to use the embedded Baritone navigation engine.",
            "\tenabled = true",
            "\t# Allow Baritone to break blocks. Disabled by default for non-destructive navigation.",
            "\tallowBreak = false",
            "\t# Allow Baritone to place blocks. Disabled by default for non-destructive navigation.",
            "\tallowPlace = false",
            "\t# Allow Baritone to move items in the player inventory.",
            "\tallowInventory = false",
            "\t# Allow Baritone to use a water bucket to survive falls.",
            "\tallowWaterBucketFall = false",
            "\t# Allow Baritone routes to enter portals.",
            "\tallowPortals = false",
            "\t# Expose Baritone's own chat command controls. CMA commands do not require this.",
            "\tchatCommands = false",
            "\t# Render Baritone's calculated path in the world.",
            "\trenderPath = false",
            "\t# Render Baritone's goal marker in the world.",
            "\trenderGoal = false",
            "\t# Maximum duration of one Baritone navigation action before CMA cancels it.",
            "\tnavigationTimeoutTicks = 12000",
            ""
    ));

    public static EditionSettings loadOrCreate(Path configDirectory) throws IOException {
        Path file = configDirectory.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            Files.createDirectories(configDirectory);
            Files.writeString(file, DEFAULT_FILE, StandardCharsets.UTF_8);
        }
        return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
    }

    public static BaritonePolicy reloadBaritonePolicy(Path configDirectory) throws IOException {
        Path file = configDirectory.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return BaritonePolicy.defaults();
        }
        return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString()).baritone();
    }

    public static EditionSettings parse(String content, String origin) {
        Map<String, String> values = new LinkedHashMap<>();
        String section = "";
        String[] lines = content.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = stripComment(lines[index]).trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("[")) {
                if (!line.endsWith("]") || line.length() < 3) {
                    throw new IllegalArgumentException(origin + " line " + (index + 1) + ": malformed section header");
                }
                section = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int separator = line.indexOf('=');
            if (separator <= 0) {
                throw new IllegalArgumentException(origin + " line " + (index + 1) + ": expected key = value");
            }
            String key = section + "." + line.substring(0, separator).trim();
            values.put(key, line.substring(separator + 1).trim());
        }

        BaritonePolicy baritoneDefaults = BaritonePolicy.defaults();
        return new EditionSettings(
                booleanValue(values, "bridge.enabled", false, origin),
                booleanValue(values, "bridge.autoArmOnStart", false, origin),
                new BridgeSettings(
                        integerValue(values, "bridge.port", 47653, origin),
                        integerValue(values, "bridge.maxRequestBytes", 65536, origin),
                        integerValue(values, "bridge.maxQueueDepth", 128, origin),
                        integerValue(values, "bridge.requestsPerMinute", 240, origin),
                        integerValue(values, "bridge.maxTimeoutTicks", 144000, origin),
                        integerValue(values, "bridge.eventHistoryLimit", 2048, origin),
                        integerValue(values, "bridge.maxEventWaitMillis", 25000, origin),
                        integerValue(values, "bridge.maxArtifactBytes", 67_108_864, origin),
                        booleanValue(values, "bridge.allowMultiplayerControl", false, origin),
                        booleanValue(values, "bridge.suppressMouseGrab", false, origin)
                ),
                booleanValue(values, "control.auditLogEnabled", true, origin),
                integerValue(values, "control.resultHistoryLimit", 256, origin),
                integerValue(values, "control.maxActionTicks", 144000, origin),
                new BaritonePolicy(
                        booleanValue(values, "baritone.enabled", baritoneDefaults.enabled(), origin),
                        booleanValue(values, "baritone.allowBreak", baritoneDefaults.allowBreak(), origin),
                        booleanValue(values, "baritone.allowPlace", baritoneDefaults.allowPlace(), origin),
                        booleanValue(values, "baritone.allowInventory", baritoneDefaults.allowInventory(), origin),
                        booleanValue(values, "baritone.allowWaterBucketFall", baritoneDefaults.allowWaterBucketFall(), origin),
                        booleanValue(values, "baritone.allowPortals", baritoneDefaults.allowPortals(), origin),
                        booleanValue(values, "baritone.chatCommands", baritoneDefaults.chatCommands(), origin),
                        booleanValue(values, "baritone.renderPath", baritoneDefaults.renderPath(), origin),
                        booleanValue(values, "baritone.renderGoal", baritoneDefaults.renderGoal(), origin),
                        integerValue(values, "baritone.navigationTimeoutTicks", baritoneDefaults.navigationTimeoutTicks(), origin)
                )
        );
    }

    private static String stripComment(String line) {
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (character == '"') {
                quoted = !quoted;
            } else if (character == '#' && !quoted) {
                return line.substring(0, index);
            }
        }
        return line;
    }

    private static boolean booleanValue(Map<String, String> values, String key, boolean fallback, String origin) {
        if (!BOOLEAN_KEYS.contains(key)) {
            throw new IllegalStateException("Undeclared boolean setting " + key);
        }
        String value = values.get(key);
        if (value == null) {
            return fallback;
        }
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException(origin + ": " + key + " must be true or false, got " + value);
        };
    }

    private static int integerValue(Map<String, String> values, String key, int fallback, String origin) {
        int[] range = INTEGER_KEYS.get(key);
        if (range == null) {
            throw new IllegalStateException("Undeclared integer setting " + key);
        }
        String value = values.get(key);
        if (value == null) {
            return fallback;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value.replace("_", ""));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(origin + ": " + key + " must be an integer, got " + value, exception);
        }
        if (parsed < range[0] || parsed > range[1]) {
            throw new IllegalArgumentException(
                    origin + ": " + key + " must be between " + range[0] + " and " + range[1] + ", got " + parsed);
        }
        return parsed;
    }
}
