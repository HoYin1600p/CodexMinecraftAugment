package com.hoyin1600p.cma.config;

import net.minecraftforge.common.ForgeConfigSpec;

public final class CmaConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.BooleanValue AUDIT_LOG_ENABLED;
    public static final ForgeConfigSpec.IntValue RESULT_HISTORY_LIMIT;
    public static final ForgeConfigSpec.IntValue MAX_ACTION_TICKS;
    public static final ForgeConfigSpec.ConfigValue<String> SPARK_START_COMMAND;
    public static final ForgeConfigSpec.ConfigValue<String> SPARK_STOP_COMMAND;
    public static final ForgeConfigSpec.BooleanValue OBSERVATIONS_ENABLED;
    public static final ForgeConfigSpec.IntValue OBSERVATION_POLL_TICKS;
    public static final ForgeConfigSpec.IntValue OBSERVATION_HEARTBEAT_TICKS;
    public static final ForgeConfigSpec.BooleanValue OBSERVE_AFTER_ACTIONS;
    public static final ForgeConfigSpec.IntValue OBSERVATION_POST_ACTION_DELAY_TICKS;
    public static final ForgeConfigSpec.IntValue OBSERVATION_HISTORY_LIMIT;
    public static final ForgeConfigSpec.IntValue OBSERVATION_MAX_WIDTH;
    public static final ForgeConfigSpec.DoubleValue OBSERVATION_JPEG_QUALITY;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        builder.push("control");
        AUDIT_LOG_ENABLED = builder
                .comment("Write completed control requests to config/cma/audit.jsonl.")
                .define("auditLogEnabled", true);
        RESULT_HISTORY_LIMIT = builder
                .comment("Number of request results retained in memory.")
                .defineInRange("resultHistoryLimit", 256, 16, 4096);
        MAX_ACTION_TICKS = builder
                .comment("Global safety timeout for one action. 144000 ticks is two hours at 20 TPS.")
                .defineInRange("maxActionTicks", 144000, 20, 1_728_000);
        builder.pop();

        builder.push("spark");
        SPARK_START_COMMAND = builder
                .comment("Spark client command used by the CMA profile start action.")
                .define("startCommand", "sparkc profiler start --thread *");
        SPARK_STOP_COMMAND = builder
                .comment("Spark client command used by the CMA profile stop action.")
                .define("stopCommand", "sparkc profiler stop");
        builder.pop();

        builder.push("observations");
        OBSERVATIONS_ENABLED = builder
                .comment("Enable local semantic observations and framebuffer captures.")
                .define("enabled", true);
        OBSERVATION_POLL_TICKS = builder
                .comment("Ticks between checks for screen or widget state changes.")
                .defineInRange("semanticPollTicks", 4, 1, 1200);
        OBSERVATION_HEARTBEAT_TICKS = builder
                .comment("Capture interval when nothing changes. Set to 0 to disable heartbeat captures.")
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

        SPEC = builder.build();
    }

    private CmaConfig() {
    }
}
