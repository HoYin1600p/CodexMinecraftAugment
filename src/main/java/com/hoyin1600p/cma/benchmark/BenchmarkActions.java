package com.hoyin1600p.cma.benchmark;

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
    private static final Set<String> MODES = Set.of("flight", "compare", "compare-exact", "diagnose", "route");
    private static final VHBenchmarkAdapter ADAPTER = new VHBenchmarkAdapter();

    private BenchmarkActions() {
    }

    public static ControlAction status() {
        return immediate("benchmark_status", "Read VH Benchmark status", context -> {
            if (!ADAPTER.available()) {
                return ActionOutcome.failure("VH Benchmark 0.2.1 or newer is not available");
            }
            return ActionOutcome.success("VH Benchmark status captured", ADAPTER.status());
        });
    }

    public static ControlAction configure(Map<String, Object> settings) {
        Map<String, Object> requested = settings == null ? Map.of() : new LinkedHashMap<>(settings);
        return immediate("benchmark_configure", "Configure VH Benchmark session", context -> {
            if (!ADAPTER.available()) {
                return ActionOutcome.failure("VH Benchmark 0.2.1 or newer is not available");
            }
            return ActionOutcome.success("VH Benchmark session configured", ADAPTER.configure(requested));
        });
    }

    public static ControlAction abort() {
        return immediate("benchmark_abort", "Abort the active VH Benchmark run", context -> {
            if (!ADAPTER.available()) {
                return ActionOutcome.failure("VH Benchmark 0.2.1 or newer is not available");
            }
            String message = ADAPTER.abort();
            return ActionOutcome.success(message, ADAPTER.status());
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
        String mode = normalizeMode(requestedMode);
        String profile = normalizeProfile(requestedProfile);
        int count = boundedCount(mode, requestedCount);
        int timeoutTicks = Math.max(20, Math.min(requestedTimeoutTicks, 144000));
        String route = routeFile == null ? "" : routeFile.trim();
        if (mode.equals("route") && route.isBlank()) {
            throw new IllegalArgumentException("routeFile is required for route benchmark mode");
        }

        return new BasicAction("benchmark_run", "Run VH Benchmark " + mode + " profile " + profile) {
            @Override
            public ActionExecution start(ControlContext context) {
                if (!ADAPTER.available()) {
                    return ignored -> ActionOutcome.failure("VH Benchmark 0.2.1 or newer is not available");
                }
                Map<String, Object> before = ADAPTER.status();
                if (mode.equals("compare-exact") && number(before, "apiVersion").intValue() < 2) {
                    return ignored -> ActionOutcome.failure(
                            "Exact-count comparisons require VH Benchmark 0.2.2 or newer"
                    );
                }
                if (bool(before, "running")) {
                    return ignored -> ActionOutcome.failure("VH Benchmark is already running");
                }
                long initialSequence = number(before, "completionSequence").longValue();
                String startMessage = ADAPTER.start(mode, profile, count, route);
                Map<String, Object> started = ADAPTER.status();
                if (!bool(started, "running")) {
                    String disableMessage = disableAfter ? ADAPTER.disable() : "";
                    Map<String, Object> failed = new LinkedHashMap<>(ADAPTER.status());
                    failed.put("startMessage", startMessage);
                    failed.put("disableMessage", disableMessage);
                    return ignored -> new ActionOutcome(false, startMessage, failed);
                }
                return new BenchmarkExecution(
                        mode, profile, count, route, timeoutTicks, disableAfter,
                        initialSequence, startMessage, Instant.now().toString()
                );
            }
        };
    }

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
        private int elapsedTicks;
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
                String startedAt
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
        }

        @Override
        public ActionOutcome tick(ControlContext context) {
            elapsedTicks++;
            Map<String, Object> status = ADAPTER.status();
            if (bool(status, "running")) {
                if (elapsedTicks < timeoutTicks) return null;
                stopped = true;
                String abortMessage = ADAPTER.abort();
                if (disableAfter) ADAPTER.disable();
                Map<String, Object> data = resultData(ADAPTER.status());
                data.put("abortMessage", abortMessage);
                return new ActionOutcome(false, "VH Benchmark exceeded its action timeout", data);
            }

            long completionSequence = number(status, "completionSequence").longValue();
            if (completionSequence <= initialSequence) {
                return new ActionOutcome(false, "VH Benchmark stopped without completing this run", resultData(status));
            }
            stopped = true;
            String error = String.valueOf(status.getOrDefault("lastCompletionError", ""));
            String resultPath = String.valueOf(status.getOrDefault("lastResultPath", ""));
            String disableMessage = disableAfter ? ADAPTER.disable() : "";
            Map<String, Object> data = resultData(disableAfter ? ADAPTER.status() : status);
            data.put("disableMessage", disableMessage);
            if (!error.isBlank() || resultPath.isBlank()) {
                return new ActionOutcome(false, "VH Benchmark completed but result writing failed: " + error, data);
            }
            return ActionOutcome.success("VH Benchmark completed", data);
        }

        @Override
        public void cancel(ControlContext context) {
            if (stopped || !ADAPTER.available()) return;
            ADAPTER.abort();
            if (disableAfter) ADAPTER.disable();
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
            return data;
        }
    }

    private static String normalizeMode(String value) {
        String mode = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            throw new IllegalArgumentException(
                    "Benchmark mode must be flight, compare, compare-exact, diagnose, or route"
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
            throw new IllegalStateException("VH Benchmark status omitted numeric " + key);
        }
        return number;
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
