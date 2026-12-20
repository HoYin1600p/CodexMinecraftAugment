package com.hoyin1600p.cma.edition.actions;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.edition.benchmark.EditionBenchmarkGuard;
import com.hoyin1600p.cma.edition.benchmark.EditionBenchmarkService;
import com.hoyin1600p.cma.edition.control.ActionContext;
import com.hoyin1600p.cma.edition.control.ActionRun;
import com.hoyin1600p.cma.edition.control.EditionAction;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.optional;
import static com.hoyin1600p.cma.edition.actions.ArgumentSchema.required;

/**
 * Registers the 5 native CMA benchmark actions with exact schema parity to root {@code BridgeActionSchemas}.
 */
public final class BenchmarkActions {
    private static final Set<String> MODES = Set.of(
            "flight", "compare", "compare-exact", "diagnose", "route",
            "render-sweep", "warm-streaming", "cold-generation", "boundary-churn",
            "create-simulation", "mixed-worst-case"
    );
    private static final int FOCUS_LOSS_LIMIT_TICKS = 1200;

    private BenchmarkActions() {
    }

    public static void register(ActionCatalog.Builder builder) {
        builder.add("benchmark.status", "benchmark", true,
                "Read native CMA benchmark status; runs alongside an active benchmark.run.",
                arguments -> status());

        builder.add("benchmark.configure", "benchmark", false,
                "Configure session-only native benchmark settings.",
                arguments -> configure(readConfigureSettings(arguments)),
                optional("speed", "number", null, "Flight speed in blocks per second.").range(0.1, 256),
                optional("preloadRuns", "integer", null, "Unmeasured preload flights.").range(0, 20),
                optional("warmupTicks", "integer", null, "Warmup ticks before each trial.").range(0, 72000),
                optional("maxTrialTicks", "integer", null, "Per-trial route timeout.").range(20, 72000),
                optional("compareCycles", "integer", null, "Default ABBA comparison cycles.").range(1, 20),
                optional("frameCsv", "boolean", null, "Write compressed raw frame data."),
                optional("forceSpectator", "boolean", null, "Temporarily request spectator mode."),
                optional("reportScreenshots", "boolean", null,
                        "Capture report screenshots during unmeasured preload and warmup phases."),
                optional("speedLadder", "array", List.of(), "Optional speed steps in blocks per second."),
                optional("renderDistanceLadder", "array", List.of(), "Optional vanilla render-distance steps."),
                optional("factoryState", "string", "unspecified", "Declared Create workload state.")
                        .oneOf("unspecified", "stopped", "kinetic", "belts", "fluids", "contraptions", "trains", "mixed"),
                optional("worldSnapshotId", "string", "unspecified", "Stable cloned-world or snapshot identifier."),
                optional("hitchThresholdMs", "number", 33.3, "Frame threshold recorded on the hitch map.").range(16, 1000),
                optional("maxHitches", "integer", 1000, "Maximum detailed hitch records per trial.").range(0, 5000),
                optional("baselineFile", "string", "", "Exact prior benchmark JSON filename; no directory components."),
                optional("independentVariables", "array", List.of(),
                        "Exact modJarFingerprints/file, configFingerprints/path, or activeMods/mod-id entries allowed to differ; requires baselineFile."));

        builder.add("benchmark.preflight", "benchmark", true,
                "Validate deterministic benchmark conditions without starting a run.",
                arguments -> preflight(readRequirements(arguments)),
                optional("expectedDimension", "string", "minecraft:overworld", "Required dimension registry ID."),
                optional("expectedRenderDistance", "integer", 32, "Required vanilla render distance.").range(0, 64),
                optional("expectedTimeOfDay", "integer", 6000, "Required world time; 6000 is noon.").range(-1, 23999),
                optional("timeTolerance", "integer", 20, "Allowed circular time drift in ticks.").range(0, 1200),
                optional("requireDaylightCycleOff", "boolean", true, "Require disabled daylight cycle."),
                optional("requireClearWeather", "boolean", true, "Require fully clear rain and thunder state."),
                optional("requireVsyncOff", "boolean", true, "Require VSync off."),
                optional("minimumFrameLimit", "integer", 260, "Minimum FPS limit; 260 is unlimited in 1.18.2.").range(0, 1000),
                optional("requireFocused", "boolean", true, "Require the Minecraft window to remain focused."),
                optional("requireSpectator", "boolean", true, "Require spectator game mode."),
                optional("requireShadersDisabled", "boolean", true, "Require shaders disabled when Oculus is available."),
                optional("requireDistantHorizonsDisabled", "boolean", true, "Require DH rendering disabled when available."),
                optional("focusGraceTicks", "integer", 40, "Sustained focus-loss grace period.").range(0, 200),
                optional("maximumStallTicks", "integer", 2400, "Maximum unchanged benchmark progress.").range(200, 72000));

        builder.add("benchmark.run", "benchmark", false,
                "Run and await an autonomous native CMA benchmark.",
                arguments -> run(
                        arguments.string("mode"),
                        arguments.string("profile"),
                        arguments.integer("count"),
                        arguments.string("routeFile"),
                        arguments.integer("timeoutTicks"),
                        arguments.bool("disableAfter"),
                        readRequirements(arguments)
                ),
                required("mode", "string", "Benchmark mode.")
                        .oneOf("flight", "compare", "compare-exact", "diagnose", "route", "render-sweep",
                                "warm-streaming", "cold-generation", "boundary-churn", "create-simulation",
                                "mixed-worst-case"),
                required("profile", "string", "Safe result profile name."),
                optional("count", "integer", 1,
                        "Flight runs, ABBA cycles, or exact trials per condition.").range(1, 100),
                optional("routeFile", "string", "", "Route filename for route mode."),
                optional("timeoutTicks", "integer", 144000, "Action-level benchmark timeout.").range(20, 144000),
                optional("disableAfter", "boolean", true,
                        "Compatibility field; the native sampler is always dormant after completion."),
                optional("expectedDimension", "string", "minecraft:overworld", "Required dimension registry ID."),
                optional("expectedRenderDistance", "integer", 32, "Required vanilla render distance.").range(0, 64),
                optional("expectedTimeOfDay", "integer", 6000, "Required world time; 6000 is noon.").range(-1, 23999),
                optional("timeTolerance", "integer", 20, "Allowed circular time drift in ticks.").range(0, 1200),
                optional("requireDaylightCycleOff", "boolean", true, "Require disabled daylight cycle."),
                optional("requireClearWeather", "boolean", true, "Require fully clear rain and thunder state."),
                optional("requireVsyncOff", "boolean", true, "Require VSync off."),
                optional("minimumFrameLimit", "integer", 260, "Minimum FPS limit; 260 is unlimited in 1.18.2.").range(0, 1000),
                optional("requireFocused", "boolean", true, "Require the Minecraft window to remain focused."),
                optional("requireSpectator", "boolean", true, "Require spectator game mode."),
                optional("requireShadersDisabled", "boolean", true, "Require shaders disabled when Oculus is available."),
                optional("requireDistantHorizonsDisabled", "boolean", true, "Require DH rendering disabled when available."),
                optional("focusGraceTicks", "integer", 40, "Sustained focus-loss grace period.").range(0, 200),
                optional("maximumStallTicks", "integer", 2400, "Maximum unchanged benchmark progress.").range(200, 72000));

        builder.add("benchmark.abort", "benchmark", false,
                "Abort the active native CMA benchmark run; runs alongside an active benchmark.run.",
                arguments -> abort());
    }

    private static Map<String, Object> readConfigureSettings(Arguments arguments) {
        Map<String, Object> settings = new LinkedHashMap<>();
        if (arguments.has("speed")) {
            settings.put("speed", arguments.number("speed"));
        }
        if (arguments.has("preloadRuns")) {
            settings.put("preloadRuns", arguments.integer("preloadRuns"));
        }
        if (arguments.has("warmupTicks")) {
            settings.put("warmupTicks", arguments.integer("warmupTicks"));
        }
        if (arguments.has("maxTrialTicks")) {
            settings.put("maxTrialTicks", arguments.integer("maxTrialTicks"));
        }
        if (arguments.has("compareCycles")) {
            settings.put("compareCycles", arguments.integer("compareCycles"));
        }
        if (arguments.has("frameCsv")) {
            settings.put("frameCsv", arguments.bool("frameCsv"));
        }
        if (arguments.has("forceSpectator")) {
            settings.put("forceSpectator", arguments.bool("forceSpectator"));
        }
        if (arguments.has("reportScreenshots")) {
            settings.put("reportScreenshots", arguments.bool("reportScreenshots"));
        }
        if (arguments.has("speedLadder")) {
            settings.put("speedLadder", toDoubleList(arguments.array("speedLadder")));
        }
        if (arguments.has("renderDistanceLadder")) {
            settings.put("renderDistanceLadder", toIntegerList(arguments.array("renderDistanceLadder")));
        }
        if (arguments.has("factoryState")) {
            settings.put("factoryState", arguments.string("factoryState"));
        }
        if (arguments.has("worldSnapshotId")) {
            settings.put("worldSnapshotId", arguments.string("worldSnapshotId"));
        }
        if (arguments.has("hitchThresholdMs")) {
            settings.put("hitchThresholdMs", arguments.number("hitchThresholdMs"));
        }
        if (arguments.has("maxHitches")) {
            settings.put("maxHitches", arguments.integer("maxHitches"));
        }
        if (arguments.has("baselineFile")) {
            settings.put("baselineFile", arguments.string("baselineFile"));
        }
        if (arguments.has("independentVariables")) {
            settings.put("independentVariables", toStringList(arguments.array("independentVariables")));
        }
        return settings;
    }

    private static EditionBenchmarkGuard.Requirements readRequirements(Arguments arguments) {
        return new EditionBenchmarkGuard.Requirements(
                arguments.string("expectedDimension"),
                arguments.integer("expectedRenderDistance"),
                arguments.integer("expectedTimeOfDay"),
                arguments.integer("timeTolerance"),
                arguments.bool("requireDaylightCycleOff"),
                arguments.bool("requireClearWeather"),
                arguments.bool("requireVsyncOff"),
                arguments.integer("minimumFrameLimit"),
                arguments.bool("requireFocused"),
                arguments.bool("requireSpectator"),
                arguments.bool("requireShadersDisabled"),
                arguments.bool("requireDistantHorizonsDisabled"),
                arguments.integer("focusGraceTicks"),
                arguments.integer("maximumStallTicks")
        );
    }

    private static List<Double> toDoubleList(JsonArray array) {
        if (array == null) {
            return List.of();
        }
        List<Double> out = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("speedLadder values must be numeric");
            }
            out.add(element.getAsDouble());
        }
        return out;
    }

    private static List<Integer> toIntegerList(JsonArray array) {
        if (array == null) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("renderDistanceLadder values must be integers");
            }
            double raw = element.getAsDouble();
            if (!Double.isFinite(raw) || raw != Math.rint(raw)
                    || raw < Integer.MIN_VALUE || raw > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("renderDistanceLadder values must be whole integers");
            }
            out.add((int) raw);
        }
        return out;
    }

    private static List<String> toStringList(JsonArray array) {
        if (array == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (!(element instanceof JsonPrimitive primitive) || !primitive.isString()) {
                throw new IllegalArgumentException("independentVariables values must be strings");
            }
            out.add(primitive.getAsString());
        }
        return out;
    }

    static EditionAction status() {
        return SimpleAction.immediate("benchmark.status", "Read native CMA benchmark status", context ->
                ActionOutcome.success("Native CMA benchmark status captured", service().status()));
    }

    static EditionAction configure(Map<String, Object> settings) {
        Map<String, Object> requested = settings == null ? Map.of() : new LinkedHashMap<>(settings);
        return SimpleAction.immediate("benchmark.configure", "Configure native CMA benchmark session", context ->
                ActionOutcome.success("Native CMA benchmark session configured", service().configure(requested)));
    }

    static EditionAction abort() {
        return SimpleAction.immediate("benchmark.abort", "Abort the active native CMA benchmark run", context -> {
            String message = service().abort("Aborted by benchmark.abort");
            return ActionOutcome.success(message, service().status());
        });
    }

    static EditionAction preflight(EditionBenchmarkGuard.Requirements requirements) {
        return SimpleAction.immediate("benchmark.preflight", "Validate deterministic benchmark conditions", context -> {
            EditionBenchmarkGuard.Report report = EditionBenchmarkGuard.inspect(
                    context.minecraft(), service().frameMonitor(), requirements);
            return new ActionOutcome(report.valid(), report.valid()
                    ? "Benchmark preflight passed"
                    : "Benchmark preflight failed: " + String.join("; ", report.failures()), report.data());
        });
    }

    static EditionAction run(
            String requestedMode,
            String requestedProfile,
            int requestedCount,
            String routeFile,
            int requestedTimeoutTicks,
            boolean disableAfter,
            EditionBenchmarkGuard.Requirements requirements
    ) {
        String mode = normalizeMode(requestedMode);
        String profile = normalizeProfile(requestedProfile);
        int count = boundedCount(mode, requestedCount);
        int timeoutTicks = Math.max(20, Math.min(requestedTimeoutTicks, 144000));
        String route = routeFile == null ? "" : routeFile.trim();
        if (mode.equals("route") && route.isBlank()) {
            throw new IllegalArgumentException("routeFile is required for route benchmark mode");
        }

        return new SimpleAction("benchmark.run", "Run native CMA benchmark " + mode + " profile " + profile, context -> {
            Map<String, Object> before = service().status();
            if (bool(before, "running")) {
                return ActionRun.completed(ActionOutcome.failure("A native CMA benchmark is already running"));
            }
            EditionBenchmarkGuard.Report preflight = EditionBenchmarkGuard.inspect(
                    context.minecraft(), service().frameMonitor(), requirements);
            if (!preflight.valid()) {
                return ActionRun.completed(new ActionOutcome(false,
                        "Benchmark refused invalid preconditions: " + String.join("; ", preflight.failures()),
                        preflight.data()));
            }
            long initialSequence = number(before, "completionSequence").longValue();
            String startMessage;
            try {
                startMessage = service().start(context.minecraft(), mode, profile, count, route);
            } catch (RuntimeException exception) {
                return ActionRun.completed(
                        ActionOutcome.failure("Native CMA benchmark could not start: " + concise(exception)));
            }
            Map<String, Object> started = service().status();
            if (!bool(started, "running")) {
                Map<String, Object> failed = new LinkedHashMap<>(started);
                failed.put("startMessage", startMessage);
                return ActionRun.completed(new ActionOutcome(false, startMessage, failed));
            }
            return new BenchmarkRun(
                    mode, profile, count, route, timeoutTicks, disableAfter,
                    initialSequence, startMessage, Instant.now().toString(), requirements, preflight.data()
            );
        });
    }

    private static final class BenchmarkRun implements ActionRun {
        private final String mode;
        private final String profile;
        private final int count;
        private final String routeFile;
        private final int timeoutTicks;
        private final boolean disableAfter;
        private final long initialSequence;
        private final String startMessage;
        private final String startedAt;
        private final EditionBenchmarkGuard.Requirements requirements;
        private final Map<String, Object> preflight;
        private int elapsedTicks;
        private int focusFailureTicks;
        private int stalledTicks;
        private String progressFingerprint = "";
        private Map<String, Object> lastGuard = Map.of();
        private boolean stopped;

        private BenchmarkRun(
                String mode,
                String profile,
                int count,
                String routeFile,
                int timeoutTicks,
                boolean disableAfter,
                long initialSequence,
                String startMessage,
                String startedAt,
                EditionBenchmarkGuard.Requirements requirements,
                Map<String, Object> preflight
        ) {
            this.mode = mode;
            this.profile = profile;
            this.count = count;
            this.routeFile = routeFile;
            this.timeoutTicks = timeoutTicks;
            this.disableAfter = disableAfter;
            this.initialSequence = initialSequence;
            this.startMessage = startMessage;
            this.startedAt = startedAt;
            this.requirements = requirements;
            this.preflight = preflight;
        }

        @Override
        public boolean managesTimeout() {
            return true;
        }

        @Override
        public ActionOutcome tick(ActionContext context) {
            elapsedTicks++;
            Map<String, Object> status = service().status();
            if (bool(status, "running")) {
                if (elapsedTicks >= timeoutTicks) {
                    return abortFailure("Native CMA benchmark exceeded its action timeout", status);
                }
                int plannedDistance = status.get("plannedRenderDistance") instanceof Number number
                        ? number.intValue() : requirements.expectedRenderDistance();
                EditionBenchmarkGuard.Report guard = EditionBenchmarkGuard.inspect(
                        context.minecraft(), service().frameMonitor(), requirements.withRenderDistance(plannedDistance));
                lastGuard = guard.data();
                if (!guard.valid()) {
                    boolean recoverableInterruption = guard.failures().stream().allMatch(failure ->
                            failure.equals("Minecraft is not the focused window")
                                    || failure.equals("a GUI screen is open"));
                    if (recoverableInterruption && !mode.equals("cold-generation")) {
                        if (++focusFailureTicks <= FOCUS_LOSS_LIMIT_TICKS) {
                            return null;
                        }
                        return abortFailure("focus_lost: Minecraft was unfocused or had a screen open for "
                                + focusFailureTicks / 20
                                + " s during the benchmark; keep the window focused and rerun", status);
                    }
                    return abortFailure("Benchmark conditions changed: " + String.join("; ", guard.failures()), status);
                }
                focusFailureTicks = 0;
                String fingerprint = progressFingerprint(status);
                if (fingerprint.equals(progressFingerprint)) {
                    stalledTicks++;
                } else {
                    progressFingerprint = fingerprint;
                    stalledTicks = 0;
                }
                if (stalledTicks >= requirements.maximumStallTicks()) {
                    return abortFailure("Native CMA benchmark progress stalled for " + stalledTicks + " ticks", status);
                }
                if (elapsedTicks < timeoutTicks) {
                    return null;
                }
                return abortFailure("Native CMA benchmark exceeded its action timeout", status);
            }

            long completionSequence = number(status, "completionSequence").longValue();
            if (completionSequence <= initialSequence) {
                return new ActionOutcome(false,
                        "Native CMA benchmark stopped without completing this run", resultData(status));
            }
            stopped = true;
            String error = String.valueOf(status.getOrDefault("lastCompletionError", ""));
            String resultPath = String.valueOf(status.getOrDefault("lastResultPath", ""));
            Map<String, Object> data = resultData(status);
            data.put("disableAfter", disableAfter);
            data.put("dormantAfterCompletion", true);
            if (!error.isBlank() || resultPath.isBlank()) {
                return new ActionOutcome(false,
                        "Native CMA benchmark completed but result writing failed: " + error, data);
            }
            if (!Boolean.TRUE.equals(status.get("valid"))) {
                return new ActionOutcome(false,
                        "Benchmark is invalid: " + status.get("validityReason"), data);
            }
            EditionBenchmarkGuard.Report postflight = EditionBenchmarkGuard.inspect(
                    context.minecraft(), service().frameMonitor(), requirements);
            data.put("postflight", postflight.data());
            if (!postflight.valid()) {
                return new ActionOutcome(false, "Benchmark completed under invalid final conditions: "
                        + String.join("; ", postflight.failures()), data);
            }
            return ActionOutcome.success("Native CMA benchmark completed", data);
        }

        @Override
        public void cancel(ActionContext context) {
            if (stopped) {
                return;
            }
            service().abort("Benchmark action cancelled");
            stopped = true;
        }

        private Map<String, Object> resultData(Map<String, Object> status) {
            Map<String, Object> data = new LinkedHashMap<>(status);
            data.put("mode", mode);
            data.put("profile", profile);
            data.put("count", count);
            data.put("routeFile", routeFile);
            data.put("elapsedTicks", elapsedTicks);
            data.put("timeoutTicks", timeoutTicks);
            data.put("startedAt", startedAt);
            data.put("startMessage", startMessage);
            data.put("preflight", preflight);
            data.put("lastGuard", lastGuard);
            data.put("stalledTicks", stalledTicks);
            data.put("focusLossTicks", focusFailureTicks);
            return data;
        }

        private ActionOutcome abortFailure(String message, Map<String, Object> status) {
            stopped = true;
            String abortMessage = service().abort(message);
            Map<String, Object> data = resultData(status);
            data.put("abortMessage", abortMessage);
            return new ActionOutcome(false, message, data);
        }

        private static String progressFingerprint(Map<String, Object> status) {
            return String.valueOf(status.getOrDefault("status", status.getOrDefault("state", ""))) + '|'
                    + status.getOrDefault("trial", status.getOrDefault("currentTrial", "")) + '|'
                    + status.getOrDefault("completedTrials", "") + '|'
                    + status.getOrDefault("completionSequence", "");
        }
    }

    private static String normalizeMode(String value) {
        String mode = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            throw new IllegalArgumentException(
                    "Benchmark mode must be flight, compare, compare-exact, diagnose, route, render-sweep, "
                            + "warm-streaming, cold-generation, boundary-churn, create-simulation, or mixed-worst-case"
            );
        }
        return mode;
    }

    private static String normalizeProfile(String value) {
        String profile = value == null ? "" : value.trim();
        if (!profile.matches("[A-Za-z0-9._-]{1,80}")) {
            throw new IllegalArgumentException(
                    "Benchmark profile must use 1-80 letters, numbers, dots, dashes, or underscores"
            );
        }
        return profile;
    }

    private static int boundedCount(String mode, int count) {
        int maximum = mode.equals("compare") || mode.equals("compare-exact") ? 20 : 100;
        if (count < 1 || count > maximum) {
            throw new IllegalArgumentException("Benchmark count must be between 1 and " + maximum + " for " + mode);
        }
        return count;
    }

    private static boolean bool(Map<String, Object> values, String key) {
        return Boolean.TRUE.equals(values.get(key));
    }

    private static Number number(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (!(value instanceof Number number)) {
            throw new IllegalStateException("Native CMA benchmark status omitted numeric " + key);
        }
        return number;
    }

    private static EditionBenchmarkService service() {
        return EditionBenchmarkService.get();
    }

    private static String concise(Throwable throwable) {
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }
}
