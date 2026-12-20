package com.hoyin1600p.cma.benchmark;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class BenchmarkAnalysis {
    private static final double MATERIAL_CHANGE_PERCENT = 2.0D;
    private static final double VARIABILITY_WARNING_PERCENT = 5.0D;

    private BenchmarkAnalysis() {
    }

    public static BenchmarkResult.BaselineComparison compareBaseline(
            BenchmarkResult current,
            BenchmarkResult baseline,
            String sourceFile
    ) {
        BenchmarkResult.Condition candidate = soleCondition(current);
        BenchmarkResult.Condition reference = soleCondition(baseline);
        if (candidate == null || reference == null
                || candidate.frameIntervals == null || reference.frameIntervals == null
                || candidate.clientCpu == null || reference.clientCpu == null) {
            return null;
        }
        BenchmarkResult.BaselineComparison comparison = new BenchmarkResult.BaselineComparison();
        comparison.sourceFile = sourceFile;
        comparison.baselineStartedAt = baseline.startedAt;
        comparison.matchingRule = "same profile, suite/cache/factory mode, route, condition, benchmark settings, files, and measured environment";
        comparison.baselineAverageFps = reference.frameIntervals.averageFps();
        comparison.currentAverageFps = candidate.frameIntervals.averageFps();
        comparison.averageFpsDeltaPercent = percentChange(
                comparison.baselineAverageFps, comparison.currentAverageFps
        );
        comparison.baselineOnePercentLowFps = reference.frameIntervals.onePercentLowFps();
        comparison.currentOnePercentLowFps = candidate.frameIntervals.onePercentLowFps();
        comparison.onePercentLowDeltaPercent = percentChange(
                comparison.baselineOnePercentLowFps, comparison.currentOnePercentLowFps
        );
        comparison.baselineP99Ms = reference.frameIntervals.p99Ms();
        comparison.currentP99Ms = candidate.frameIntervals.p99Ms();
        comparison.p99ImprovementPercent = lowerIsBetter(
                comparison.baselineP99Ms, comparison.currentP99Ms
        );
        comparison.baselineClientCpuAverageMs = reference.clientCpu.averageMs();
        comparison.currentClientCpuAverageMs = candidate.clientCpu.averageMs();
        comparison.clientCpuImprovementPercent = lowerIsBetter(
                comparison.baselineClientCpuAverageMs, comparison.currentClientCpuAverageMs
        );
        comparison.baselineGcTimeMs = reference.gcDelta == null ? 0L : reference.gcDelta.timeMs();
        comparison.currentGcTimeMs = candidate.gcDelta == null ? 0L : candidate.gcDelta.timeMs();
        comparison.gcTimeImprovementPercent = lowerIsBetter(
                comparison.baselineGcTimeMs, comparison.currentGcTimeMs
        );
        return comparison;
    }

    public static List<BenchmarkResult.Finding> findings(BenchmarkResult result) {
        List<BenchmarkResult.Finding> findings = new ArrayList<>();
        if (!result.valid || !"Completed all measured trials".equals(result.stopReason)) {
            findings.add(finding("warning", "Run did not finish normally",
                    "Stop reason: " + safe(result.stopReason) + ". Treat the measurements as partial evidence."));
        }
        if (result.trials.isEmpty()) {
            findings.add(finding("warning", "No measured trials",
                    "The run produced no measured frame series, so performance conclusions are unavailable."));
            return findings;
        }

        long incomplete = result.trials.stream().filter(trial -> !trial.completedRoute).count();
        if (incomplete > 0) {
            findings.add(finding("warning", "Incomplete route traversal",
                    incomplete + " of " + result.trials.size() + " trials reached the trial timeout before finishing the route."));
        }

        if (result.comparison != null) addWithinRunComparison(findings, result.comparison);
        if (result.baselineComparison != null) addBaselineComparison(findings, result.baselineComparison);
        else if (result.comparison == null) {
            findings.add(finding("info", "No matching prior baseline",
                    "This report describes the current run only. A later run with the same profile, suite/cache/factory mode, route, condition, benchmark settings, file fingerprints, and measured environment will compare against it automatically."));
        }

        for (BenchmarkResult.Condition condition : result.conditions) {
            addConditionFindings(findings, condition);
        }
        addSuiteFindings(findings, result);
        if (result.screenshots.isEmpty()) {
            findings.add(finding("info", "No benchmark screenshots",
                    "Screenshot capture was disabled, unavailable, or did not complete before the report deadline. Measurements are unaffected."));
        }
        return List.copyOf(findings);
    }

    private static void addWithinRunComparison(
            List<BenchmarkResult.Finding> findings,
            BenchmarkResult.Comparison comparison
    ) {
        double fps = comparison.averageFpsDeltaPercent;
        String severity = changeSeverity(fps);
        findings.add(finding(severity, "VRO enabled versus disabled",
                "Average FPS " + signed(fps) + ", 1% low "
                        + signed(comparison.onePercentLowDeltaPercent) + ", p99 frame-time improvement "
                        + signed(comparison.frameP99ImprovementPercent) + ", and client render CPU improvement "
                        + signed(comparison.clientCpuAverageImprovementPercent) + ". Positive values favor VRO enabled."));
    }

    private static void addBaselineComparison(
            List<BenchmarkResult.Finding> findings,
            BenchmarkResult.BaselineComparison comparison
    ) {
        double fps = comparison.averageFpsDeltaPercent;
        findings.add(finding(changeSeverity(fps), "Change from matching prior run",
                "Against " + safe(comparison.sourceFile) + ": average FPS " + signed(fps)
                        + ", 1% low " + signed(comparison.onePercentLowDeltaPercent)
                        + ", p99 frame-time improvement " + signed(comparison.p99ImprovementPercent)
                        + ", and client render CPU improvement " + signed(comparison.clientCpuImprovementPercent)
                        + ". Changes within +/-" + number(MATERIAL_CHANGE_PERCENT)
                        + "% are labeled informational rather than improvements or regressions."));
    }

    private static void addConditionFindings(
            List<BenchmarkResult.Finding> findings,
            BenchmarkResult.Condition condition
    ) {
        if (condition.frameIntervals == null || condition.clientCpu == null) return;
        double mean = condition.trialAverageFpsMean;
        double variability = mean <= 0.0D ? 0.0D
                : condition.trialAverageFpsStandardDeviation * 100.0D / mean;
        if (variability > VARIABILITY_WARNING_PERCENT) {
            findings.add(finding("warning", "High trial variability: " + safe(condition.condition),
                    "Average-FPS standard deviation was " + number(variability)
                            + "% of the trial mean. Increase repetitions and inspect the timeline before attributing a regression."));
        }
        if (condition.trials >= 2) {
            findings.add(finding("info", "Repeatability interval: " + safe(condition.condition),
                    "Mean average FPS was " + number(condition.trialAverageFpsMean) + " with an approximate 95% confidence interval of +/-"
                            + number(condition.trialAverageFpsCi95) + " FPS across " + condition.trials + " trials."));
        }

        BenchmarkFrameStats frame = condition.frameIntervals;
        if (frame.frames() > 0 && frame.over50Ms() > 0) {
            double hitchRate = frame.over50Ms() * 100.0D / frame.frames();
            findings.add(finding(hitchRate >= 1.0D ? "warning" : "info",
                    "Frame hitches: " + safe(condition.condition),
                    frame.over50Ms() + " frames exceeded 50 ms (" + number(hitchRate)
                            + "%); " + frame.over100Ms() + " exceeded 100 ms."));
        }

        double frameMs = frame.averageMs();
        double cpuMs = condition.clientCpu.averageMs();
        if (frameMs > 0.0D && condition.clientCpu.frames() > 0) {
            double share = cpuMs * 100.0D / frameMs;
            if (share >= 75.0D) {
                findings.add(finding("info", "Client render CPU pressure: " + safe(condition.condition),
                        "Measured render-tick CPU averaged " + number(share)
                                + "% of the frame interval, indicating substantial client-side CPU pressure."));
            } else if (share <= 35.0D) {
                findings.add(finding("info", "Work outside measured render CPU: " + safe(condition.condition),
                        "Measured render-tick CPU averaged only " + number(share)
                                + "% of the frame interval. GPU work, waiting, game-thread work, or chunk/server activity may dominate; this is not a definitive GPU diagnosis."));
            }
        }
    }

    private static void addSuiteFindings(List<BenchmarkResult.Finding> findings, BenchmarkResult result) {
        double maximumMspt = 0.0D;
        int maximumMeshQueue = 0;
        int maximumUploadQueue = 0;
        int maximumCreateBlocks = 0;
        double maximumAllocation = 0.0D;
        for (BenchmarkResult.Trial trial : result.trials) {
            for (BenchmarkResult.ContextSnapshot sample : trial.periodicContext) {
                maximumMspt = Math.max(maximumMspt, sample.integratedServerMspt);
                maximumMeshQueue = Math.max(maximumMeshQueue, sample.meshQueueDepth);
                maximumUploadQueue = Math.max(maximumUploadQueue, sample.uploadQueueDepth);
                maximumCreateBlocks = Math.max(maximumCreateBlocks, sample.createBlockEntityCount);
                maximumAllocation = Math.max(maximumAllocation, sample.clientAllocationMiBPerSecond);
            }
        }

        List<String> candidates = new ArrayList<>();
        if (maximumMspt >= 45.0D) candidates.add("integrated-server-bound (MSPT reached " + number(maximumMspt) + ")");
        if (maximumMeshQueue >= 8 || maximumUploadQueue >= 4) {
            candidates.add("chunk-meshing/upload pressure (queues reached " + maximumMeshQueue + "/" + maximumUploadQueue + ")");
        }
        boolean gpuEvidence = result.conditions.stream().anyMatch(condition -> condition.gpuFrame != null
                && condition.gpuFrame.frames() > 0 && condition.clientCpu != null
                && condition.clientCpu.frames() > 0
                && condition.gpuFrame.averageMs() > condition.clientCpu.averageMs() * 0.85D);
        if (gpuEvidence) candidates.add("GPU-bound candidate (timer-query work approached or exceeded measured render CPU)");
        boolean renderEvidence = result.conditions.stream().anyMatch(condition -> condition.frameIntervals != null
                && condition.clientCpu != null && condition.clientCpu.frames() > 0
                && condition.frameIntervals.averageMs() > 0.0D
                && condition.clientCpu.averageMs() / condition.frameIntervals.averageMs() >= 0.75D);
        if (renderEvidence) candidates.add("client render-thread-bound candidate");
        if (result.gcDelta != null && result.gcDelta.timeMs() >= 500L) candidates.add("memory/GC pressure");

        if (candidates.isEmpty()) {
            findings.add(finding("info", "No dominant bottleneck classified",
                    "Available telemetry did not cross CMA's conservative server, GPU, render-thread, chunk-queue, or GC thresholds. This is not proof that the run was unconstrained."));
        } else {
            findings.add(finding("info", "Cautious bottleneck candidates",
                    String.join("; ", candidates) + ". These are telemetry-supported candidates, not root-cause claims."));
        }
        if (maximumCreateBlocks > 0) {
            findings.add(finding("info", "Create workload observed",
                    "Coarse client-side discovery saw up to " + maximumCreateBlocks
                            + " Create block entities. Factory state was labeled " + safe(result.factoryState)
                            + "; use separate stopped/running runs for causal comparison."));
        }
        if (maximumAllocation >= 256.0D) {
            findings.add(finding("warning", "High client-thread allocation rate",
                    "Observed allocation reached " + number(maximumAllocation)
                            + " MiB/s in a one-second sample. Inspect GC timing and a separate Spark/allocation replay."));
        }
        if (result.conditions.size() > 1 && result.comparison == null) {
            BenchmarkResult.Condition best = result.conditions.stream()
                    .max((a, b) -> Double.compare(a.frameIntervals.averageFps(), b.frameIntervals.averageFps())).orElse(null);
            BenchmarkResult.Condition worst = result.conditions.stream()
                    .min((a, b) -> Double.compare(a.frameIntervals.averageFps(), b.frameIntervals.averageFps())).orElse(null);
            if (best != null && worst != null) {
                findings.add(finding("info", "Load-ladder range",
                        "Across configured workload steps, average FPS ranged from "
                                + number(worst.frameIntervals.averageFps()) + " to "
                                + number(best.frameIntervals.averageFps())
                                + ". Review the condition table to identify the saturation step."));
            }
        }
    }

    private static BenchmarkResult.Condition soleCondition(BenchmarkResult result) {
        return result != null && result.conditions != null && result.conditions.size() == 1
                ? result.conditions.get(0) : null;
    }

    private static BenchmarkResult.Finding finding(String severity, String title, String detail) {
        return new BenchmarkResult.Finding(severity, title, detail);
    }

    private static String changeSeverity(double percent) {
        if (percent >= MATERIAL_CHANGE_PERCENT) return "improvement";
        if (percent <= -MATERIAL_CHANGE_PERCENT) return "regression";
        return "info";
    }

    private static double percentChange(double baseline, double candidate) {
        return baseline == 0.0D ? 0.0D : (candidate - baseline) * 100.0D / baseline;
    }

    private static double lowerIsBetter(double baseline, double candidate) {
        return baseline == 0.0D ? 0.0D : (baseline - candidate) * 100.0D / baseline;
    }

    private static String signed(double value) {
        return String.format(Locale.ROOT, "%+.2f%%", value);
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
