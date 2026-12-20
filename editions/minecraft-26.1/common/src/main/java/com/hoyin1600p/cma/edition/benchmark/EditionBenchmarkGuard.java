package com.hoyin1600p.cma.edition.benchmark;

import com.hoyin1600p.cma.control.FrameMonitor;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Edition-shared deterministic benchmark precondition guard matching root {@code BenchmarkGuard}.
 * All Minecraft-version-specific reads go through {@link BenchmarkCompat}.
 */
public final class EditionBenchmarkGuard {
    private EditionBenchmarkGuard() {
    }

    public static Report inspect(Minecraft minecraft, FrameMonitor frameMonitor, Requirements requirements) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        Requirements effective = requirements == null ? Requirements.deterministic() : requirements;

        boolean worldReady = minecraft != null
                && minecraft.player != null
                && minecraft.level != null
                && minecraft.gameMode != null;
        values.put("worldReady", worldReady);
        if (!worldReady) {
            failures.add("player/world is not ready");
            return new Report(false, failures, values);
        }

        String dimension = safe(BenchmarkCompat.dimensionId(minecraft));
        String gameMode = safe(BenchmarkCompat.gameModeName(minecraft));
        long dayTime = Math.floorMod(BenchmarkCompat.dayTime(minecraft), 24000L);
        Boolean daylightCycle = BenchmarkCompat.daylightCycleEnabled(minecraft);
        boolean clearWeather = BenchmarkCompat.clearWeather(minecraft);
        boolean screenClosed = ClientCompat.screen(minecraft) == null;
        boolean focused = BenchmarkCompat.isWindowFocused(minecraft);
        int renderDistance = BenchmarkCompat.renderDistance(minecraft);
        boolean vsync = BenchmarkCompat.vsyncEnabled(minecraft);
        int frameLimit = BenchmarkCompat.framerateLimit(minecraft);
        double lastFrameMilliseconds = frameMonitor == null ? 0.0D : frameMonitor.lastFrameMilliseconds();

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

        if (!minecraft.player.isAlive()) {
            failures.add("player is not alive");
        }
        if (!screenClosed) {
            failures.add("a GUI screen is open");
        }
        if (effective.requireFocused() && !focused) {
            failures.add("Minecraft is not the focused window");
        }
        if (!effective.expectedDimension().isBlank() && !effective.expectedDimension().equals(dimension)) {
            failures.add("dimension is " + dimension + ", expected " + effective.expectedDimension());
        }
        if (effective.requireSpectator() && !"spectator".equals(gameMode)) {
            failures.add("game mode is " + gameMode + ", expected spectator");
        }
        if (effective.expectedRenderDistance() > 0 && renderDistance != effective.expectedRenderDistance()) {
            failures.add("render distance is " + renderDistance + ", expected " + effective.expectedRenderDistance());
        }
        if (effective.expectedTimeOfDay() >= 0
                && circularDistance(dayTime, effective.expectedTimeOfDay()) > effective.timeTolerance()) {
            failures.add("time is " + dayTime + ", expected " + effective.expectedTimeOfDay()
                    + " +/- " + effective.timeTolerance());
        }
        if (effective.requireDaylightCycleOff()) {
            if (daylightCycle == null) {
                failures.add("daylight cycle could not be verified on this server");
            } else if (daylightCycle) {
                failures.add("daylight cycle is enabled");
            }
        }
        if (effective.requireClearWeather() && !clearWeather) {
            failures.add("weather is not fully clear");
        }
        if (effective.requireVsyncOff() && vsync) {
            failures.add("VSync is enabled");
        }
        if (effective.minimumFrameLimit() > 0 && frameLimit < effective.minimumFrameLimit()) {
            failures.add("frame limit is " + frameLimit + ", expected at least " + effective.minimumFrameLimit());
        }
        if (!(lastFrameMilliseconds > 0.0D) || !Double.isFinite(lastFrameMilliseconds)) {
            failures.add("render heartbeat is unavailable");
        }

        Map<String, Object> stack = BenchmarkCompat.renderStackStatus(minecraft);
        if (stack == null) {
            stack = Map.of();
        }
        values.put("renderStack", stack);
        Map<String, Object> shaders = nested(stack, "shaders");
        Map<String, Object> distantHorizons = nested(stack, "distantHorizons");
        if (effective.requireShadersDisabled()
                && Boolean.TRUE.equals(shaders.get("available"))
                && Boolean.TRUE.equals(shaders.get("enabled"))) {
            failures.add("shaders are enabled");
        }
        if (effective.requireDistantHorizonsDisabled()
                && Boolean.TRUE.equals(distantHorizons.get("available"))
                && Boolean.TRUE.equals(distantHorizons.get("renderingEnabled"))) {
            failures.add("Distant Horizons rendering is enabled");
        }

        return new Report(failures.isEmpty(), failures, values);
    }

    static long circularDistance(long actual, long expected) {
        long normalizedActual = Math.floorMod(actual, 24000L);
        long normalizedExpected = Math.floorMod(expected, 24000L);
        long difference = Math.abs(normalizedActual - normalizedExpected);
        return Math.min(difference, 24000L - difference);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nested(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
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
            return new Requirements(
                    expectedDimension, planned, expectedTimeOfDay, timeTolerance,
                    requireDaylightCycleOff, requireClearWeather, requireVsyncOff, minimumFrameLimit,
                    requireFocused, requireSpectator, requireShadersDisabled, requireDistantHorizonsDisabled,
                    focusGraceTicks, maximumStallTicks
            );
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
        public Report {
            failures = failures == null ? List.of() : List.copyOf(failures);
            values = values == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        public Map<String, Object> data() {
            Map<String, Object> result = new LinkedHashMap<>(values);
            result.put("valid", valid);
            result.put("failures", failures);
            return result;
        }
    }
}
