package com.hoyin1600p.cma.benchmark;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import com.hoyin1600p.cma.api.ControlAction;
import com.hoyin1600p.cma.control.ControlContext;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class BenchmarkActions {
    private static final Set<String> MODES = Set.of(
            "flight", "compare", "compare-exact", "diagnose", "route",
            "render-sweep", "warm-streaming", "cold-generation", "boundary-churn",
            "create-simulation", "mixed-worst-case"
    );
    private BenchmarkActions() {
    }

    public static ControlAction status() {
        return immediate("benchmark.status", "Read native CMA benchmark status", context ->
                ActionOutcome.success("Native CMA benchmark status captured", service().status()));
    }

    public static ControlAction configure(Map<String, Object> settings) {
        Map<String, Object> requested = settings == null ? Map.of() : new LinkedHashMap<>(settings);
        return immediate("benchmark.configure", "Configure native CMA benchmark session", context ->
                ActionOutcome.success("Native CMA benchmark session configured", service().configure(requested)));
    }

    public static ControlAction abort() {
        return immediate("benchmark.abort", "Abort the active native CMA benchmark run", context -> {
            String message = service().abort("Aborted by benchmark.abort");
            return ActionOutcome.success(message, service().status());
        });
    }

    public static ControlAction preflight(BenchmarkGuard.Requirements requirements) {
        return immediate("benchmark.preflight", "Validate deterministic benchmark conditions", context -> {
            BenchmarkGuard.Report report = BenchmarkGuard.inspect(context.minecraft(), requirements);
            return new ActionOutcome(report.valid(), report.valid()
                    ? "Benchmark preflight passed"
                    : "Benchmark preflight failed: " + String.join("; ", report.failures()), report.data());
        });
    }

    public static ControlAction run(
            String requestedMode,
            String requestedProfile,
            int requestedCount,
            String routeFile,
            int requestedTimeoutTicks,
            boolean disableAfter
    ) {
        return run(requestedMode, requestedProfile, requestedCount, routeFile,
                requestedTimeoutTicks, disableAfter, BenchmarkGuard.Requirements.deterministic());
    }

    public static ControlAction run(
            String requestedMode,
            String requestedProfile,
            int requestedCount,
            String routeFile,
            int requestedTimeoutTicks,
            boolean disableAfter,
            BenchmarkGuard.Requirements requirements
    ) {
        String mode = normalizeMode(requestedMode);
        String profile = normalizeProfile(requestedProfile);
        int count = boundedCount(mode, requestedCount);
        int timeoutTicks = Math.max(20, Math.min(requestedTimeoutTicks, 144000));
        String route = routeFile == null ? "" : routeFile.trim();
        if (mode.equals("route") && route.isBlank()) {
            throw new IllegalArgumentException("routeFile is required for route benchmark mode");
        }

        return new BasicAction("benchmark.run", "Run native CMA benchmark " + mode + " profile " + profile) {
            @Override
            public ActionExecution start(ControlContext context) {
                Map<String, Object> before = service().status();
                if (bool(before, "running")) {
                    return ignored -> ActionOutcome.failure("A native CMA benchmark is already running");
                }
                BenchmarkGuard.Report preflight = BenchmarkGuard.inspect(context.minecraft(), requirements);
                if (!preflight.valid()) {
                    return ignored -> new ActionOutcome(false,
                            "Benchmark refused invalid preconditions: " + String.join("; ", preflight.failures()),
                            preflight.data());
                }
                long initialSequence = number(before, "completionSequence").longValue();
                String startMessage;
                try {
                    startMessage = service().start(mode, profile, count, route);
                } catch (RuntimeException exception) {
                    return ignored -> ActionOutcome.failure("Native CMA benchmark could not start: " + concise(exception));
                }
                Map<String, Object> started = service().status();
                if (!bool(started, "running")) {
                    Map<String, Object> failed = new LinkedHashMap<>(service().status());
                    failed.put("startMessage", startMessage);
                    return ignored -> new ActionOutcome(false, startMessage, failed);
                }
                return new BenchmarkExecution(
                        mode, profile, count, route, timeoutTicks, disableAfter,
                        initialSequence, startMessage, Instant.now().toString(), requirements, preflight.data()
                );
            }
        };
    }

    /** Sustained focus loss (or an open screen) longer than this fails the run instead of waiting indefinitely. */
    static final int FOCUS_LOSS_LIMIT_TICKS = 1200;

    private static final class BenchmarkExecution implements ActionExecution {
        private final String mode;
        private final String profile;
        private final int count;
        private final String routeFile;
        private final int timeoutTicks;
        private final boolean disableAfter;
        private final long initialSequence;
        private final String startMessage;
        private final String startedAt;
        private final BenchmarkGuard.Requirements requirements;
        private final Map<String, Object> preflight;
        private int elapsedTicks;
        private int focusFailureTicks;
        private int stalledTicks;
        private String progressFingerprint = "";
        private Map<String, Object> lastGuard = Map.of();
        private boolean stopped;

        private BenchmarkExecution(
                String mode,
                String profile,
                int count,
                String routeFile,
                int timeoutTicks,
                boolean disableAfter,
                long initialSequence,
                String startMessage,
                String startedAt,
                BenchmarkGuard.Requirements requirements,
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
        public ActionOutcome tick(ControlContext context) {
            elapsedTicks++;
            Map<String, Object> status = service().status();
            if (bool(status, "running")) {
                if (elapsedTicks >= timeoutTicks) return abortFailure("Native CMA benchmark exceeded its action timeout", status);
                int plannedDistance = ((Number) status.getOrDefault("plannedRenderDistance", requirements.expectedRenderDistance())).intValue();
                BenchmarkGuard.Report guard = BenchmarkGuard.inspect(context.minecraft(), requirements.withRenderDistance(plannedDistance));
                lastGuard = guard.data();
                if (!guard.valid()) {
                    boolean recoverableInterruption = guard.failures().stream().allMatch(failure ->
                            failure.equals("Minecraft is not the focused window")
                                    || failure.equals("a GUI screen is open"));
                    if (recoverableInterruption && !mode.equals("cold-generation")) {
                        if (++focusFailureTicks <= FOCUS_LOSS_LIMIT_TICKS) return null;
                        return abortFailure("focus_lost: Minecraft was unfocused or had a screen open for "
                                + focusFailureTicks / 20 + " s during the benchmark; keep the window focused and rerun", status);
                    }
                    return abortFailure("Benchmark conditions changed: "
                            + String.join("; ", guard.failures()), status);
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
                if (elapsedTicks < timeoutTicks) return null;
                return abortFailure("Native CMA benchmark exceeded its action timeout", status);
            }

            long completionSequence = number(status, "completionSequence").longValue();
            if (completionSequence <= initialSequence) {
                return new ActionOutcome(false, "Native CMA benchmark stopped without completing this run", resultData(status));
            }
            stopped = true;
            String error = String.valueOf(status.getOrDefault("lastCompletionError", ""));
            String resultPath = String.valueOf(status.getOrDefault("lastResultPath", ""));
            Map<String, Object> data = resultData(status);
            data.put("disableAfter", disableAfter);
            data.put("dormantAfterCompletion", true);
            if (!error.isBlank() || resultPath.isBlank()) {
                return new ActionOutcome(false, "Native CMA benchmark completed but result writing failed: " + error, data);
            }
            if (!Boolean.TRUE.equals(status.get("valid"))) {
                return new ActionOutcome(false, "Benchmark is invalid: " + status.get("validityReason"), data);
            }
            BenchmarkGuard.Report postflight = BenchmarkGuard.inspect(context.minecraft(), requirements);
            data.put("postflight", postflight.data());
            if (!postflight.valid()) {
                return new ActionOutcome(false, "Benchmark completed under invalid final conditions: "
                        + String.join("; ", postflight.failures()), data);
            }
            return ActionOutcome.success("Native CMA benchmark completed", data);
        }

        @Override
        public void cancel(ControlContext context) {
            if (stopped) return;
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

    private static NativeBenchmarkService service() {
        return CodexMinecraftAugment.benchmark();
    }

    private static String concise(Throwable throwable) {
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        return cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
    }

    private static ControlAction immediate(String type, String description, ImmediateOperation operation) {
        return new BasicAction(type, description) {
            @Override
            public ActionExecution start(ControlContext context) {
                return tickContext -> operation.run(tickContext);
            }
        };
    }

    @FunctionalInterface
    private interface ImmediateOperation {
        ActionOutcome run(ControlContext context);
    }

    private abstract static class BasicAction implements ControlAction {
        private final String type;
        private final String description;

        private BasicAction(String type, String description) {
            this.type = type;
            this.description = description;
        }

        @Override
        public final String type() {
            return type;
        }

        @Override
        public final String describe() {
            return description;
        }
    }
}
