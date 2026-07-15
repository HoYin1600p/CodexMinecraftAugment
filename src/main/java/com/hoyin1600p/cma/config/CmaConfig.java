package com.hoyin1600p.cma.config;

import net.minecraftforge.common.ForgeConfigSpec;

public final class CmaConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.BooleanValue AUDIT_LOG_ENABLED;
    public static final ForgeConfigSpec.IntValue RESULT_HISTORY_LIMIT;
    public static final ForgeConfigSpec.IntValue MAX_ACTION_TICKS;
    public static final ForgeConfigSpec.ConfigValue<String> SPARK_START_COMMAND;
    public static final ForgeConfigSpec.ConfigValue<String> SPARK_STOP_COMMAND;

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

        SPEC = builder.build();
    }

    private CmaConfig() {
    }
}
