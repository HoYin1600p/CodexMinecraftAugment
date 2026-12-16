package com.hoyin1600p.cma.config;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.core.file.FileConfig;
import com.electronwill.nightconfig.toml.TomlFormat;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.ModConfig;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

public final class CmaConfig {
    public static final String CLIENT_CONFIG_RELATIVE_PATH = "cma/cma-client.toml";
    public static final ForgeConfigSpec SPEC;
    private static final List<ForgeConfigSpec.ConfigValue<?>> BARITONE_CONFIG_VALUES;
    private static volatile ModConfig activeClientConfig;

    public static final ForgeConfigSpec.BooleanValue AUDIT_LOG_ENABLED;
    public static final ForgeConfigSpec.IntValue RESULT_HISTORY_LIMIT;
    public static final ForgeConfigSpec.IntValue MAX_ACTION_TICKS;
    public static final ForgeConfigSpec.BooleanValue CONTROL_HUD_ENABLED;
    public static final ForgeConfigSpec.BooleanValue DEFENSE_ENABLED;
    public static final ForgeConfigSpec.BooleanValue BACKGROUND_CONTROL_ENABLED;
    public static final ForgeConfigSpec.ConfigValue<String> SPARK_START_COMMAND;
    public static final ForgeConfigSpec.ConfigValue<String> SPARK_STOP_COMMAND;
    public static final ForgeConfigSpec.BooleanValue OBSERVATIONS_ENABLED;
    public static final ForgeConfigSpec.IntValue OBSERVATION_POLL_TICKS;
    public static final ForgeConfigSpec.BooleanValue OBSERVATION_HEARTBEAT_ENABLED;
    public static final ForgeConfigSpec.IntValue OBSERVATION_HEARTBEAT_TICKS;
    public static final ForgeConfigSpec.BooleanValue OBSERVE_AFTER_ACTIONS;
    public static final ForgeConfigSpec.IntValue OBSERVATION_POST_ACTION_DELAY_TICKS;
    public static final ForgeConfigSpec.IntValue OBSERVATION_HISTORY_LIMIT;
    public static final ForgeConfigSpec.IntValue OBSERVATION_MAX_WIDTH;
    public static final ForgeConfigSpec.DoubleValue OBSERVATION_JPEG_QUALITY;
    public static final ForgeConfigSpec.BooleanValue BARITONE_ENABLED;
    public static final ForgeConfigSpec.BooleanValue BARITONE_ALLOW_BREAK;
    public static final ForgeConfigSpec.BooleanValue BARITONE_ALLOW_PLACE;
    public static final ForgeConfigSpec.BooleanValue BARITONE_ALLOW_INVENTORY;
    public static final ForgeConfigSpec.BooleanValue BARITONE_ALLOW_WATER_BUCKET_FALL;
    public static final ForgeConfigSpec.BooleanValue BARITONE_ALLOW_PORTALS;
    public static final ForgeConfigSpec.BooleanValue BARITONE_CHAT_COMMANDS;
    public static final ForgeConfigSpec.BooleanValue BARITONE_RENDER_PATH;
    public static final ForgeConfigSpec.BooleanValue BARITONE_RENDER_GOAL;
    public static final ForgeConfigSpec.IntValue BARITONE_NAVIGATION_TIMEOUT_TICKS;
    public static final ForgeConfigSpec.DoubleValue WORLD_MAX_WALK_DISTANCE;
    public static final ForgeConfigSpec.IntValue WORLD_MOVEMENT_TIMEOUT_TICKS;
    public static final ForgeConfigSpec.IntValue WORLD_MOVEMENT_STALL_TICKS;
    public static final ForgeConfigSpec.IntValue WORLD_MAX_BLOCK_SCAN_RADIUS;
    public static final ForgeConfigSpec.IntValue WORLD_BLOCK_SCAN_BUDGET_PER_TICK;
    public static final ForgeConfigSpec.DoubleValue WORLD_MAX_ENTITY_RADIUS;
    public static final ForgeConfigSpec.IntValue WORLD_MAX_INSPECTION_RESULTS;
    public static final ForgeConfigSpec.IntValue WORLD_INTERACTION_SETTLE_TICKS;
    public static final ForgeConfigSpec.BooleanValue DIAGNOSTICS_CAPTURE_ON_HITCH;
    public static final ForgeConfigSpec.IntValue DIAGNOSTICS_LOG_TAIL_LINES;
    public static final ForgeConfigSpec.IntValue DIAGNOSTICS_MAX_CONFIG_BYTES;
    public static final ForgeConfigSpec.IntValue SPARK_REPORT_TIMEOUT_TICKS;
    public static final ForgeConfigSpec.BooleanValue SPARK_AUTO_PROFILE_ON_HITCHES;
    public static final ForgeConfigSpec.IntValue SPARK_AUTO_PROFILE_HITCH_COUNT;
    public static final ForgeConfigSpec.IntValue SPARK_AUTO_PROFILE_DURATION_TICKS;
    public static final ForgeConfigSpec.IntValue SPARK_AUTO_PROFILE_COOLDOWN_TICKS;
    public static final ForgeConfigSpec.BooleanValue BRIDGE_ENABLED;
    public static final ForgeConfigSpec.BooleanValue BRIDGE_AUTO_ARM_ON_START;
    public static final ForgeConfigSpec.IntValue BRIDGE_PORT;
    public static final ForgeConfigSpec.IntValue BRIDGE_MAX_REQUEST_BYTES;
    public static final ForgeConfigSpec.IntValue BRIDGE_MAX_QUEUE_DEPTH;
    public static final ForgeConfigSpec.IntValue BRIDGE_REQUESTS_PER_MINUTE;
    public static final ForgeConfigSpec.IntValue BRIDGE_MAX_TIMEOUT_TICKS;
    public static final ForgeConfigSpec.IntValue BRIDGE_EVENT_HISTORY_LIMIT;
    public static final ForgeConfigSpec.IntValue BRIDGE_MAX_EVENT_WAIT_MILLIS;
    public static final ForgeConfigSpec.IntValue BRIDGE_MAX_ARTIFACT_BYTES;
    public static final ForgeConfigSpec.BooleanValue BRIDGE_ALLOW_MULTIPLAYER_CONTROL;
    public static final ForgeConfigSpec.BooleanValue BRIDGE_SUPPRESS_MOUSE_GRAB;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        builder.push("control");
        BACKGROUND_CONTROL_ENABLED = builder.comment("Allow explicitly claimed exclusive background control sessions; never sends desktop input.")
                .define("allowBackgroundControl", false);
        AUDIT_LOG_ENABLED = builder
                .comment("Write completed control requests to CMA's external per-instance runtime directory.")
                .define("auditLogEnabled", true);
        RESULT_HISTORY_LIMIT = builder
                .comment("Number of request results retained in memory.")
                .defineInRange("resultHistoryLimit", 256, 16, 4096);
        MAX_ACTION_TICKS = builder
                .comment("Global safety timeout for one action. 144000 ticks is two hours at 20 TPS.")
                .defineInRange("maxActionTicks", 144000, 20, 1_728_000);
        CONTROL_HUD_ENABLED = builder
                .comment("Show a small green CMA CONTROL indicator while CMA is actively controlling the client.")
                .define("hudIndicator", true);
        DEFENSE_ENABLED = builder
                .comment("Permit explicitly armed bounded survival defense. Defense is never armed automatically.")
                .define("defenseEnabled", true);
        builder.pop();

        builder.push("bridge");
        BRIDGE_ENABLED = builder
                .comment("Start the authenticated loopback bridge during client setup. Disabled by default.")
                .define("enabled", false);
        BRIDGE_AUTO_ARM_ON_START = builder
                .comment(
                        "Arm the bridge when it starts and after a safe singleplayer login. Disabled by default.",
                        "Use only in isolated automation instances: this allows authenticated",
                        "state-changing actions from the title screen without a local arm command."
                )
                .define("autoArmOnStart", false);
        BRIDGE_PORT = builder
                .comment("IPv4 loopback TCP port used by the bridge.")
                .defineInRange("port", 47653, 1024, 65535);
        BRIDGE_MAX_REQUEST_BYTES = builder
                .comment("Maximum HTTP request body size accepted by the bridge.")
                .defineInRange("maxRequestBytes", 65536, 1024, 1_048_576);
        BRIDGE_MAX_QUEUE_DEPTH = builder
                .comment("Maximum CMA queue depth accepted from the bridge.")
                .defineInRange("maxQueueDepth", 128, 1, 4096);
        BRIDGE_REQUESTS_PER_MINUTE = builder
                .comment("Authenticated and unauthenticated bridge requests allowed per minute.")
                .defineInRange("requestsPerMinute", 240, 10, 10000);
        BRIDGE_MAX_TIMEOUT_TICKS = builder
                .comment("Maximum per-request timeout accepted from the bridge.")
                .defineInRange("maxTimeoutTicks", 144000, 20, 1_728_000);
        BRIDGE_EVENT_HISTORY_LIMIT = builder
                .comment("Number of bridge lifecycle events retained for reconnecting controllers.")
                .defineInRange("eventHistoryLimit", 2048, 64, 65536);
        BRIDGE_MAX_EVENT_WAIT_MILLIS = builder
                .comment("Maximum duration of one authenticated event long-poll request.")
                .defineInRange("maxEventWaitMillis", 25000, 100, 60000);
        BRIDGE_MAX_ARTIFACT_BYTES = builder
                .comment("Maximum size of one observation image or approved artifact download.")
                .defineInRange("maxArtifactBytes", 67_108_864, 1_048_576, 536_870_912);
        BRIDGE_ALLOW_MULTIPLAYER_CONTROL = builder
                .comment("Allow armed bridge actions to mutate the client while connected to multiplayer.")
                .define("allowMultiplayerControl", false);
        BRIDGE_SUPPRESS_MOUSE_GRAB = builder
                .comment("Suppress native GLFW mouse grab and cursor warping so hidden or background test clients never bind the OS mouse cursor.")
                .define("suppressMouseGrab", false);
        builder.pop();

        builder.push("spark");
        SPARK_START_COMMAND = builder
                .comment("Spark client command used by the CMA profile start action.")
                .define("startCommand", "sparkc profiler start --thread *");
        SPARK_STOP_COMMAND = builder
                .comment("Spark client command used by the CMA profile stop action.")
                .define("stopCommand", "sparkc profiler stop");
        SPARK_REPORT_TIMEOUT_TICKS = builder
                .comment("Ticks a timed Spark session waits for the report URL after stopping.")
                .defineInRange("reportTimeoutTicks", 1200, 20, 12000);
        SPARK_AUTO_PROFILE_ON_HITCHES = builder
                .comment("Automatically queue a timed Spark profile after repeated 50 ms frames. Disabled by default.")
                .define("autoProfileOnHitches", false);
        SPARK_AUTO_PROFILE_HITCH_COUNT = builder
                .comment("Hitches observed in a 10-second window before an automatic Spark profile is queued.")
                .defineInRange("autoProfileHitchCount", 4, 2, 100);
        SPARK_AUTO_PROFILE_DURATION_TICKS = builder
                .comment("Duration of an automatically triggered Spark profile.")
                .defineInRange("autoProfileDurationTicks", 1200, 100, 144000);
        SPARK_AUTO_PROFILE_COOLDOWN_TICKS = builder
                .comment("Minimum client ticks between automatic Spark profiles.")
                .defineInRange("autoProfileCooldownTicks", 12000, 1200, 1_728_000);
        builder.pop();

        builder.push("diagnostics");
        DIAGNOSTICS_CAPTURE_ON_HITCH = builder
                .comment("Request a correlated observation whenever a frame takes at least 50 ms.")
                .define("captureOnHitch", true);
        DIAGNOSTICS_LOG_TAIL_LINES = builder
                .comment("Maximum latest.log lines included in a diagnostic bundle.")
                .defineInRange("logTailLines", 4000, 100, 50000);
        DIAGNOSTICS_MAX_CONFIG_BYTES = builder
                .comment("Maximum size of one allowlisted config file included in a diagnostic bundle.")
                .defineInRange("maxConfigFileBytes", 2_000_000, 1024, 20_000_000);
        builder.pop();

        builder.push("observations");
        OBSERVATIONS_ENABLED = builder
                .comment("Enable local semantic observations and framebuffer captures.")
                .define("enabled", true);
        OBSERVATION_POLL_TICKS = builder
                .comment("Ticks between checks for screen or widget state changes.")
                .defineInRange("semanticPollTicks", 4, 1, 1200);
        OBSERVATION_HEARTBEAT_ENABLED = builder
                .comment("Take periodic captures even when nothing changes. Off by default: agents capture on demand,",
                        "and screen changes and completed actions still trigger captures. Turn on (or use the",
                        "observe.heartbeat action for one session) for visual or render testing: flicker, corruption,",
                        "frozen-frame hunting, or watching a scene over time.")
                .define("heartbeatEnabled", false);
        OBSERVATION_HEARTBEAT_TICKS = builder
                .comment("Heartbeat capture interval when heartbeatEnabled is true. 0 also disables heartbeat captures.")
                .defineInRange("heartbeatTicks", 100, 0, 72000);
        OBSERVE_AFTER_ACTIONS = builder
                .comment("Request an observation after CMA finishes a state-changing action.")
                .define("captureAfterActions", true);
        OBSERVATION_POST_ACTION_DELAY_TICKS = builder
                .comment("Ticks to wait after an action before capturing its settled visual result.")
                .defineInRange("postActionDelayTicks", 2, 0, 1200);
        OBSERVATION_HISTORY_LIMIT = builder
                .comment("Number of timestamped observation image/manifest pairs retained. Set to 0 for latest files only.")
                .defineInRange("historyLimit", 100, 0, 10000);
        OBSERVATION_MAX_WIDTH = builder
                .comment("Maximum JPEG width. Larger framebuffers are proportionally downscaled. Set to 0 for native width.")
                .defineInRange("maxImageWidth", 1280, 0, 16384);
        OBSERVATION_JPEG_QUALITY = builder
                .comment("JPEG quality for observation images.")
                .defineInRange("jpegQuality", 0.84D, 0.1D, 1.0D);
        builder.pop();

        builder.push("baritone");
        BARITONE_ENABLED = builder
                .comment("Allow CMA actions to use the embedded Baritone navigation engine.")
                .define("enabled", true);
        BARITONE_ALLOW_BREAK = builder
                .comment("Allow Baritone to break blocks. Disabled by default for non-destructive navigation.")
                .define("allowBreak", false);
        BARITONE_ALLOW_PLACE = builder
                .comment("Allow Baritone to place blocks. Disabled by default for non-destructive navigation.")
                .define("allowPlace", false);
        BARITONE_ALLOW_INVENTORY = builder
                .comment("Allow Baritone to move items in the player inventory.")
                .define("allowInventory", false);
        BARITONE_ALLOW_WATER_BUCKET_FALL = builder
                .comment("Allow Baritone to use a water bucket to survive falls.")
                .define("allowWaterBucketFall", false);
        BARITONE_ALLOW_PORTALS = builder
                .comment("Allow Baritone routes to enter portals.")
                .define("allowPortals", false);
        BARITONE_CHAT_COMMANDS = builder
                .comment("Expose Baritone's own chat command controls. CMA commands do not require this.")
                .define("chatCommands", false);
        BARITONE_RENDER_PATH = builder
                .comment("Render Baritone's calculated path in the world.")
                .define("renderPath", false);
        BARITONE_RENDER_GOAL = builder
                .comment("Render Baritone's goal marker in the world.")
                .define("renderGoal", false);
        BARITONE_NAVIGATION_TIMEOUT_TICKS = builder
                .comment("Maximum duration of one Baritone navigation action before CMA cancels it.")
                .defineInRange("navigationTimeoutTicks", 12000, 20, 144000);
        builder.pop();

        builder.push("worldInteraction");
        WORLD_MAX_WALK_DISTANCE = builder
                .comment("Maximum distance accepted by one normal-input walk action.")
                .defineInRange("maxWalkDistance", 256.0D, 0.0D, 4096.0D);
        WORLD_MOVEMENT_TIMEOUT_TICKS = builder
                .comment("Maximum duration of one normal-input walk action.")
                .defineInRange("movementTimeoutTicks", 2400, 20, 144000);
        WORLD_MOVEMENT_STALL_TICKS = builder
                .comment("Consecutive motionless ticks before a walk reports an obstruction or server correction stall.")
                .defineInRange("movementStallTicks", 40, 5, 1200);
        WORLD_MAX_BLOCK_SCAN_RADIUS = builder
                .comment("Maximum spherical radius for a bounded loaded-block inspection.")
                .defineInRange("maxBlockScanRadius", 32, 1, 128);
        WORLD_BLOCK_SCAN_BUDGET_PER_TICK = builder
                .comment("Candidate block positions inspected per client tick.")
                .defineInRange("blockScanBudgetPerTick", 4096, 64, 65536);
        WORLD_MAX_ENTITY_RADIUS = builder
                .comment("Maximum radius for nearby loaded-entity inspection.")
                .defineInRange("maxEntityRadius", 128.0D, 1.0D, 1024.0D);
        WORLD_MAX_INSPECTION_RESULTS = builder
                .comment("Maximum block or entity records returned by one inspection action.")
                .defineInRange("maxInspectionResults", 256, 1, 4096);
        WORLD_INTERACTION_SETTLE_TICKS = builder
                .comment("Ticks retained after a verified use or attack input to observe its immediate result.")
                .defineInRange("interactionSettleTicks", 2, 1, 40);
        builder.pop();

        SPEC = builder.build();
        BARITONE_CONFIG_VALUES = List.of(
                BARITONE_ENABLED,
                BARITONE_ALLOW_BREAK,
                BARITONE_ALLOW_PLACE,
                BARITONE_ALLOW_INVENTORY,
                BARITONE_ALLOW_WATER_BUCKET_FALL,
                BARITONE_ALLOW_PORTALS,
                BARITONE_CHAT_COMMANDS,
                BARITONE_RENDER_PATH,
                BARITONE_RENDER_GOAL,
                BARITONE_NAVIGATION_TIMEOUT_TICKS
        );
    }

    public static void bindClientConfig(ModConfig config) {
        if (config != null && config.getSpec() == SPEC) {
            activeClientConfig = config;
        }
    }

    /**
     * Synchronously reloads the bound {@code config/cma/cma-client.toml} from disk without writing
     * back to the file, validates present {@code [baritone]} values against
     * {@link ForgeConfigSpec.ValueSpec} before reloading, and invalidates {@link ForgeConfigSpec}
     * caches so policy updates take effect immediately. Rejects malformed or invalid
     * {@code [baritone]} config without changing live policy; returns {@code false} if no client
     * {@link ModConfig} is bound or the file is missing.
     */
    public static boolean reloadFromDisk() {
        ModConfig config = activeClientConfig;
        if (config == null || !(config.getConfigData() instanceof CommentedFileConfig fileConfig)) {
            return false;
        }
        Path configPath = resolveBoundConfigPath(config, fileConfig);
        return reloadIntoFileConfig(configPath, fileConfig);
    }

    /**
     * Package-private read-only reload into a real {@link CommentedFileConfig} (used by
     * {@link #reloadFromDisk()} and unit tests exercising {@code .autosave()} configs).
     */
    static synchronized boolean reloadIntoFileConfig(Path configPath, CommentedFileConfig fileConfig) {
        if (fileConfig == null || configPath == null || !Files.isRegularFile(configPath)) {
            return false;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            // Parse and validate [baritone] keys before calling load() so malformed or invalid
            // config is rejected without touching the live CommentedFileConfig or policy.
            CommentedConfig parsed = parseAndValidateBaritoneConfig(configPath);
            try {
                fileConfig.load();
            } catch (RuntimeException failure) {
                throw new IllegalStateException(
                        "Failed to reload CMA client config at " + configPath + ": " + failure.getMessage(),
                        failure
                );
            }
            if (baritoneValuesMatch(parsed, fileConfig)) {
                if (SPEC.isLoaded()) {
                    SPEC.afterReload();
                } else {
                    SPEC.setConfig(fileConfig);
                }
                return true;
            }
        }
        throw new IllegalStateException(
                "CMA client config at " + configPath + " changed concurrently during reload; retry baritone.policy"
        );
    }

    private static boolean baritoneValuesMatch(CommentedConfig parsed, CommentedConfig loaded) {
        UnmodifiableConfig spec = SPEC.getSpec();
        for (ForgeConfigSpec.ConfigValue<?> configValue : BARITONE_CONFIG_VALUES) {
            List<String> path = configValue.getPath();
            boolean inParsed = parsed.contains(path);
            boolean inLoaded = loaded.contains(path);
            if (inParsed) {
                if (!inLoaded || !Objects.equals(parsed.get(path), loaded.get(path))) {
                    return false;
                }
            } else if (inLoaded) {
                ForgeConfigSpec.ValueSpec valueSpec = spec.get(path);
                if (valueSpec == null || !Objects.equals(valueSpec.getDefault(), loaded.get(path))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static CommentedConfig parseAndValidateBaritoneConfig(Path configPath) {
        CommentedConfig parsed;
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            parsed = TomlFormat.instance().createParser().parse(reader);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException(
                    "Failed to parse CMA client config at " + configPath + ": " + failure.getMessage(),
                    failure
            );
        }
        UnmodifiableConfig spec = SPEC.getSpec();
        for (ForgeConfigSpec.ConfigValue<?> configValue : BARITONE_CONFIG_VALUES) {
            List<String> path = configValue.getPath();
            if (!parsed.contains(path)) {
                continue;
            }
            Object raw = parsed.get(path);
            ForgeConfigSpec.ValueSpec valueSpec = spec.get(path);
            if (valueSpec != null && !valueSpec.test(raw)) {
                throw new IllegalStateException(
                        "Invalid CMA client config value for " + String.join(".", path)
                                + " in " + configPath + ": " + raw
                );
            }
        }
        return parsed;
    }

    private static Path resolveBoundConfigPath(ModConfig config, FileConfig fileConfig) {
        if (fileConfig.getNioPath() != null) {
            return fileConfig.getNioPath();
        }
        return config.getFullPath();
    }

    private CmaConfig() {
    }
}
