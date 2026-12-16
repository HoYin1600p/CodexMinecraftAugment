package com.hoyin1600p.cma.baritone;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared non-destructive Baritone client policy matching root {@code [baritone]} config defaults and ranges.
 * Pure Java 17 with zero Minecraft or Baritone imports so both root and all editions compile this class directly.
 */
public record BaritonePolicy(
        boolean enabled,
        boolean allowBreak,
        boolean allowPlace,
        boolean allowInventory,
        boolean allowWaterBucketFall,
        boolean allowPortals,
        boolean chatCommands,
        boolean renderPath,
        boolean renderGoal,
        int navigationTimeoutTicks
) {
    public static final int DEFAULT_NAVIGATION_TIMEOUT_TICKS = 12000;
    public static final int MIN_NAVIGATION_TIMEOUT_TICKS = 20;
    public static final int MAX_NAVIGATION_TIMEOUT_TICKS = 144000;

    public static final List<String> TOML_KEYS = List.of(
            "enabled",
            "allowBreak",
            "allowPlace",
            "allowInventory",
            "allowWaterBucketFall",
            "allowPortals",
            "chatCommands",
            "renderPath",
            "renderGoal",
            "navigationTimeoutTicks"
    );

    private static final BaritonePolicy DEFAULTS = new BaritonePolicy(
            true,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            false,
            DEFAULT_NAVIGATION_TIMEOUT_TICKS
    );

    public BaritonePolicy {
        if (navigationTimeoutTicks < MIN_NAVIGATION_TIMEOUT_TICKS
                || navigationTimeoutTicks > MAX_NAVIGATION_TIMEOUT_TICKS) {
            throw new IllegalArgumentException(
                    "baritone.navigationTimeoutTicks must be between "
                            + MIN_NAVIGATION_TIMEOUT_TICKS
                            + " and "
                            + MAX_NAVIGATION_TIMEOUT_TICKS
                            + ", got "
                            + navigationTimeoutTicks
            );
        }
    }

    public static BaritonePolicy defaults() {
        return DEFAULTS;
    }

    public BaritonePolicy withEnabled(boolean value) {
        return new BaritonePolicy(
                value,
                allowBreak,
                allowPlace,
                allowInventory,
                allowWaterBucketFall,
                allowPortals,
                chatCommands,
                renderPath,
                renderGoal,
                navigationTimeoutTicks
        );
    }

    /**
     * Returns the policy status map using the exact key set and insertion order of root CMA.
     */
    public Map<String, Object> asStatusMap() {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("allowBreak", allowBreak);
        policy.put("allowPlace", allowPlace);
        policy.put("allowInventory", allowInventory);
        policy.put("allowWaterBucketFall", allowWaterBucketFall);
        policy.put("allowPortals", allowPortals);
        policy.put("chatCommands", chatCommands);
        policy.put("renderPath", renderPath);
        policy.put("renderGoal", renderGoal);
        policy.put("navigationTimeoutTicks", navigationTimeoutTicks);
        return Collections.unmodifiableMap(policy);
    }
}
