package com.hoyin1600p.cma.benchmark;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.GameRules;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class BenchmarkGuard {
    private BenchmarkGuard() {
    }

    public static Report inspect(Minecraft minecraft, Requirements requirements) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();

        boolean worldReady = minecraft.player != null && minecraft.level != null && minecraft.gameMode != null;
        values.put("worldReady", worldReady);
        if (!worldReady) {
            failures.add("player/world is not ready");
            return new Report(false, failures, values);
        }

        String dimension = minecraft.level.dimension().location().toString();
        String gameMode = minecraft.gameMode.getPlayerMode().getName();
        long dayTime = Math.floorMod(minecraft.level.getDayTime(), 24000L);
        boolean daylightCycle = minecraft.level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT);
        boolean clearWeather = !minecraft.level.isRaining()
                && !minecraft.level.isThundering()
                && minecraft.level.getRainLevel(1.0F) <= 0.001F
                && minecraft.level.getThunderLevel(1.0F) <= 0.001F;
        boolean screenClosed = minecraft.screen == null;
        boolean focused = minecraft.isWindowActive();
        int renderDistance = minecraft.options.renderDistance;
        boolean vsync = minecraft.options.enableVsync;
        int frameLimit = minecraft.options.framerateLimit;
        double lastFrameMilliseconds = CodexMinecraftAugment.frameMonitor().lastFrameMilliseconds();

        values.put("dimension", dimension);
        values.put("gameMode", gameMode);
        values.put("dayTime", dayTime);
        values.put("daylightCycle", daylightCycle);
        values.put("clearWeather", clearWeather);
        values.put("screenClosed", screenClosed);
        values.put("focused", focused);
        values.put("renderDistance", renderDistance);
        values.put("vsync", vsync);
        values.put("frameLimit", frameLimit);
        values.put("lastFrameMilliseconds", lastFrameMilliseconds);

        if (!minecraft.player.isAlive()) failures.add("player is not alive");
        if (!screenClosed) failures.add("a GUI screen is open");
        if (requirements.requireFocused() && !focused) failures.add("Minecraft is not the focused window");
        if (!requirements.expectedDimension().isBlank()
                && !requirements.expectedDimension().equals(dimension)) {
            failures.add("dimension is " + dimension + ", expected " + requirements.expectedDimension());
        }
        if (requirements.requireSpectator() && !"spectator".equals(gameMode)) {
            failures.add("game mode is " + gameMode + ", expected spectator");
        }
        if (requirements.expectedRenderDistance() > 0
                && renderDistance != requirements.expectedRenderDistance()) {
            failures.add("render distance is " + renderDistance + ", expected "
                    + requirements.expectedRenderDistance());
        }
        if (requirements.expectedTimeOfDay() >= 0
                && circularDistance(dayTime, requirements.expectedTimeOfDay()) > requirements.timeTolerance()) {
            failures.add("time is " + dayTime + ", expected " + requirements.expectedTimeOfDay()
                    + " +/- " + requirements.timeTolerance());
        }
        if (requirements.requireDaylightCycleOff() && daylightCycle) {
            failures.add("daylight cycle is enabled");
        }
        if (requirements.requireClearWeather() && !clearWeather) failures.add("weather is not fully clear");
        if (requirements.requireVsyncOff() && vsync) failures.add("VSync is enabled");
        if (requirements.minimumFrameLimit() > 0 && frameLimit < requirements.minimumFrameLimit()) {
            failures.add("frame limit is " + frameLimit + ", expected at least " + requirements.minimumFrameLimit());
        }
        if (!(lastFrameMilliseconds > 0.0D) || !Double.isFinite(lastFrameMilliseconds)) {
            failures.add("render heartbeat is unavailable");
        }

        Map<String, Object> stack = CodexMinecraftAugment.diagnostics().renderStack().status();
        values.put("renderStack", stack);
        Map<String, Object> shaders = nested(stack, "shaders");
        Map<String, Object> distantHorizons = nested(stack, "distantHorizons");
        if (requirements.requireShadersDisabled()
                && Boolean.TRUE.equals(shaders.get("available"))
                && Boolean.TRUE.equals(shaders.get("enabled"))) {
            failures.add("shaders are enabled");
        }
        if (requirements.requireDistantHorizonsDisabled()
                && Boolean.TRUE.equals(distantHorizons.get("available"))
                && Boolean.TRUE.equals(distantHorizons.get("renderingEnabled"))) {
            failures.add("Distant Horizons rendering is enabled");
        }

        return new Report(failures.isEmpty(), failures, values);
    }

    private static long circularDistance(long actual, long expected) {
        long difference = Math.abs(actual - Math.floorMod(expected, 24000L));
        return Math.min(difference, 24000L - difference);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nested(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    public record Requirements(
            String expectedDimension,
            int expectedRenderDistance,
            int expectedTimeOfDay,
            int timeTolerance,
            boolean requireDaylightCycleOff,
            boolean requireClearWeather,
            boolean requireVsyncOff,
            int minimumFrameLimit,
            boolean requireFocused,
            boolean requireSpectator,
            boolean requireShadersDisabled,
            boolean requireDistantHorizonsDisabled,
            int focusGraceTicks,
            int maximumStallTicks
    ) {
        public static Requirements deterministic() {
            return new Requirements(
                    "minecraft:overworld", 32, 6000, 20,
                    true, true, true, 260, true, true,
                    true, true, 40, 2400
            );
        }

        public Requirements withRenderDistance(int planned) {
            return new Requirements(expectedDimension, planned, expectedTimeOfDay, timeTolerance,
                    requireDaylightCycleOff, requireClearWeather, requireVsyncOff, minimumFrameLimit,
                    requireFocused, requireSpectator, requireShadersDisabled, requireDistantHorizonsDisabled,
                    focusGraceTicks, maximumStallTicks);
        }

        public Requirements {
            expectedDimension = expectedDimension == null ? "" : expectedDimension.trim();
            expectedRenderDistance = Math.max(0, Math.min(expectedRenderDistance, 64));
            expectedTimeOfDay = expectedTimeOfDay < 0 ? -1 : Math.floorMod(expectedTimeOfDay, 24000);
            timeTolerance = Math.max(0, Math.min(timeTolerance, 1200));
            minimumFrameLimit = Math.max(0, Math.min(minimumFrameLimit, 1000));
            focusGraceTicks = Math.max(0, Math.min(focusGraceTicks, 200));
            maximumStallTicks = Math.max(200, Math.min(maximumStallTicks, 72000));
        }
    }

    public record Report(boolean valid, List<String> failures, Map<String, Object> values) {
        public Map<String, Object> data() {
            Map<String, Object> result = new LinkedHashMap<>(values);
            result.put("valid", valid);
            result.put("failures", failures);
            return result;
        }
    }
}
