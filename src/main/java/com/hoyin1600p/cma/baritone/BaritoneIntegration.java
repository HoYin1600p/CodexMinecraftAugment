package com.hoyin1600p.cma.baritone;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.Goal;
import com.hoyin1600p.cma.config.CmaConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BaritoneIntegration {
    public static final String VERSION = "1.8.6";
    public static final String COMMIT = "1d090d4292542f855963aa7e3d4bcc9662ac2e11";

    private static final Logger LOGGER = LogManager.getLogger("cma/baritone");

    private IBaritone primary;
    private String initializationError = "Not initialized";
    private String runtimeSource = "";

    public void initialize() {
        try {
            verifySingleRuntime();
            primary = BaritoneAPI.getProvider().getPrimaryBaritone();
            applyPolicy();
            initializationError = "";
            LOGGER.info("CMA initialized embedded Baritone {} at commit {}", VERSION, COMMIT);
        } catch (Throwable throwable) {
            primary = null;
            initializationError = throwable.toString();
            LOGGER.error("CMA could not initialize embedded Baritone", throwable);
        }
    }

    public void applyPolicy() {
        Settings settings = BaritoneAPI.getSettings();
        settings.allowBreak.value = CmaConfig.BARITONE_ALLOW_BREAK.get();
        settings.allowPlace.value = CmaConfig.BARITONE_ALLOW_PLACE.get();
        settings.allowInventory.value = CmaConfig.BARITONE_ALLOW_INVENTORY.get();
        settings.allowWaterBucketFall.value = CmaConfig.BARITONE_ALLOW_WATER_BUCKET_FALL.get();
        settings.enterPortal.value = CmaConfig.BARITONE_ALLOW_PORTALS.get();
        settings.chatControl.value = CmaConfig.BARITONE_CHAT_COMMANDS.get();
        settings.chatControlAnyway.value = CmaConfig.BARITONE_CHAT_COMMANDS.get();
        settings.prefixControl.value = CmaConfig.BARITONE_CHAT_COMMANDS.get();
        settings.renderPath.value = CmaConfig.BARITONE_RENDER_PATH.get();
        settings.renderGoal.value = CmaConfig.BARITONE_RENDER_GOAL.get();
        settings.renderGoalXZBeacon.value = false;
        settings.disconnectOnArrival.value = false;
        settings.notificationOnPathComplete.value = false;

        if (!settings.allowBreak.value) {
            settings.allowBreakAnyway.value.clear();
        }
    }

    public IBaritone requirePrimary() {
        if (!CmaConfig.BARITONE_ENABLED.get()) {
            throw new IllegalStateException("Baritone navigation is disabled in the CMA client config");
        }
        if (primary == null) {
            throw new IllegalStateException("Baritone is unavailable: " + initializationError);
        }
        return primary;
    }

    public ScopedPolicy beginScopedHarvest(Collection<Block> allowedBlocks) {
        IBaritone baritone = requirePrimary();
        Settings settings = BaritoneAPI.getSettings();
        ScopedPolicy snapshot = new ScopedPolicy(
                settings.allowBreak.value,
                settings.allowPlace.value,
                settings.allowInventory.value,
                new ArrayList<>(settings.allowBreakAnyway.value)
        );
        baritone.getPathingBehavior().cancelEverything();
        settings.allowBreak.value = false;
        settings.allowPlace.value = false;
        settings.allowInventory.value = true;
        settings.allowBreakAnyway.value = new ArrayList<>(allowedBlocks);
        return snapshot;
    }

    public void restorePolicy(ScopedPolicy snapshot) {
        if (snapshot == null) {
            applyPolicy();
            return;
        }
        Settings settings = BaritoneAPI.getSettings();
        settings.allowBreak.value = snapshot.allowBreak();
        settings.allowPlace.value = snapshot.allowPlace();
        settings.allowInventory.value = snapshot.allowInventory();
        settings.allowBreakAnyway.value = new ArrayList<>(snapshot.allowBreakAnyway());
    }

    public boolean stop() {
        if (primary == null) {
            return false;
        }
        return primary.getPathingBehavior().cancelEverything();
    }
    public boolean isPathing() { return primary != null && primary.getPathingBehavior().isPathing(); }

    public Status status() {
        if (primary == null) {
            return new Status(false, false, false, "", initializationError, runtimeSource, policy());
        }
        Goal goal = primary.getPathingBehavior().getGoal();
        return new Status(
                true,
                CmaConfig.BARITONE_ENABLED.get(),
                primary.getPathingBehavior().isPathing(),
                goal == null ? "" : goal.toString(),
                initializationError,
                runtimeSource,
                policy()
        );
    }

    private void verifySingleRuntime() throws Exception {
        Enumeration<URL> resources = BaritoneIntegration.class.getClassLoader()
                .getResources("baritone/api/BaritoneAPI.class");
        List<String> locations = new ArrayList<>();
        while (resources.hasMoreElements()) {
            locations.add(resources.nextElement().toString());
        }
        if (locations.size() != 1) {
            throw new IllegalStateException(
                    "Expected exactly one Baritone runtime, found " + locations.size() + ": " + locations
            );
        }
        runtimeSource = locations.get(0);
    }

    public Map<String, Object> navigationData(Minecraft minecraft, BlockPos target, int radius) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("engine", "Baritone");
        data.put("baritoneVersion", VERSION);
        data.put("targetX", target.getX());
        data.put("targetY", target.getY());
        data.put("targetZ", target.getZ());
        data.put("radius", radius);
        if (minecraft.player != null) {
            BlockPos position = minecraft.player.blockPosition();
            data.put("playerX", position.getX());
            data.put("playerY", position.getY());
            data.put("playerZ", position.getZ());
        }
        return data;
    }

    private Map<String, Object> policy() {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("allowBreak", CmaConfig.BARITONE_ALLOW_BREAK.get());
        policy.put("allowPlace", CmaConfig.BARITONE_ALLOW_PLACE.get());
        policy.put("allowInventory", CmaConfig.BARITONE_ALLOW_INVENTORY.get());
        policy.put("allowWaterBucketFall", CmaConfig.BARITONE_ALLOW_WATER_BUCKET_FALL.get());
        policy.put("allowPortals", CmaConfig.BARITONE_ALLOW_PORTALS.get());
        policy.put("chatCommands", CmaConfig.BARITONE_CHAT_COMMANDS.get());
        policy.put("renderPath", CmaConfig.BARITONE_RENDER_PATH.get());
        policy.put("renderGoal", CmaConfig.BARITONE_RENDER_GOAL.get());
        policy.put("navigationTimeoutTicks", CmaConfig.BARITONE_NAVIGATION_TIMEOUT_TICKS.get());
        return policy;
    }

    public record Status(
            boolean initialized,
            boolean enabled,
            boolean pathing,
            String goal,
            String error,
            String runtimeSource,
            Map<String, Object> policy
    ) {
    }

    public record ScopedPolicy(
            boolean allowBreak,
            boolean allowPlace,
            boolean allowInventory,
            List<Block> allowBreakAnyway
    ) {
    }
}
