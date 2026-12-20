package com.hoyin1600p.cma.benchmark;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure-Java aggregation and comparison helpers shared across Minecraft editions. */
public final class BenchmarkAggregation {
    private BenchmarkAggregation() {
    }

    public static List<BenchmarkResult.Condition> aggregateConditions(List<BenchmarkResult.Trial> trials) {
        Map<String, List<BenchmarkResult.Trial>> grouped = new LinkedHashMap<>();
        for (BenchmarkResult.Trial trial : trials) {
            if (!trial.completedRoute || trial.frameIntervals == null || trial.frameIntervals.frames() == 0) continue;
            grouped.computeIfAbsent(trial.condition, ignored -> new ArrayList<>()).add(trial);
        }
        List<BenchmarkResult.Condition> out = new ArrayList<>();
        grouped.forEach((name, group) -> {
            BenchmarkResult.Condition condition = new BenchmarkResult.Condition();
            condition.condition = name;
            condition.vroOptimizationsEnabled = group.get(0).vroOptimizationsEnabled;
            condition.trials = group.size();
            condition.frameIntervals = BenchmarkFrameStats.fromNanos(concatenate(group, true));
            condition.clientCpu = BenchmarkFrameStats.fromNanos(concatenate(group, false));
            condition.gpuFrame = BenchmarkFrameStats.fromNanos(concatenateGpu(group));
            long gcCount = 0L, gcTime = 0L;
            double[] averageFps = new double[group.size()];
            double[] p99 = new double[group.size()];
            double[] cpu = new double[group.size()];
            for (int index = 0; index < group.size(); index++) {
                BenchmarkResult.Trial trial = group.get(index);
                if (trial.gcDelta != null) {
                    gcCount += trial.gcDelta.count();
                    gcTime += trial.gcDelta.timeMs();
                }
                averageFps[index] = trial.frameIntervals.averageFps();
                p99[index] = trial.frameIntervals.p99Ms();
                cpu[index] = trial.clientCpu.averageMs();
            }
            condition.gcDelta = new BenchmarkResult.GcSnapshot(gcCount, gcTime);
            condition.trialAverageFpsMean = mean(averageFps);
            condition.trialAverageFpsStandardDeviation = standardDeviation(averageFps);
            condition.trialAverageFpsCi95 = confidence95(averageFps);
            condition.trialP99MsMean = mean(p99);
            condition.trialP99MsStandardDeviation = standardDeviation(p99);
            condition.trialP99MsCi95 = confidence95(p99);
            condition.trialClientCpuAverageMsMean = mean(cpu);
            condition.trialClientCpuAverageMsStandardDeviation = standardDeviation(cpu);
            condition.trialClientCpuAverageMsCi95 = confidence95(cpu);
            out.add(condition);
        });
        return out;
    }

    public static BenchmarkResult.Comparison comparison(List<BenchmarkResult.Condition> conditions) {
        BenchmarkResult.Condition enabled = null, disabled = null;
        for (BenchmarkResult.Condition condition : conditions) {
            if (condition.condition.equals("vro-enabled")) enabled = condition;
            if (condition.condition.equals("vro-disabled")) disabled = condition;
        }
        if (enabled == null || disabled == null) return null;
        BenchmarkResult.Comparison out = new BenchmarkResult.Comparison();
        out.enabledTrials = enabled.trials;
        out.disabledTrials = disabled.trials;
        out.enabledFrames = enabled.frameIntervals.frames();
        out.disabledFrames = disabled.frameIntervals.frames();
        out.averageFpsDelta = enabled.frameIntervals.averageFps() - disabled.frameIntervals.averageFps();
        out.averageFpsDeltaPercent = percentChange(disabled.frameIntervals.averageFps(), enabled.frameIntervals.averageFps());
        out.onePercentLowDeltaPercent = percentChange(disabled.frameIntervals.onePercentLowFps(), enabled.frameIntervals.onePercentLowFps());
        out.pointOnePercentLowDeltaPercent = percentChange(disabled.frameIntervals.pointOnePercentLowFps(), enabled.frameIntervals.pointOnePercentLowFps());
        out.frameP99ImprovementPercent = lowerIsBetter(disabled.frameIntervals.p99Ms(), enabled.frameIntervals.p99Ms());
        out.frameP999ImprovementPercent = lowerIsBetter(disabled.frameIntervals.p999Ms(), enabled.frameIntervals.p999Ms());
        out.clientCpuAverageImprovementPercent = lowerIsBetter(disabled.clientCpu.averageMs(), enabled.clientCpu.averageMs());
        out.clientCpuP99ImprovementPercent = lowerIsBetter(disabled.clientCpu.p99Ms(), enabled.clientCpu.p99Ms());
        out.enabledGcCount = enabled.gcDelta.count();
        out.disabledGcCount = disabled.gcDelta.count();
        out.enabledGcTimeMs = enabled.gcDelta.timeMs();
        out.disabledGcTimeMs = disabled.gcDelta.timeMs();
        out.gcCountImprovementPercent = lowerIsBetter(disabled.gcDelta.count(), enabled.gcDelta.count());
        out.gcTimeImprovementPercent = lowerIsBetter(disabled.gcDelta.timeMs(), enabled.gcDelta.timeMs());
        return out;
    }

    public static long[] concatenate(List<BenchmarkResult.Trial> trials, boolean intervals) {
        int length = trials.stream().mapToInt(trial -> intervals
                ? trial.rawIntervalsNanos.length : trial.rawCpuNanos.length).sum();
        long[] out = new long[length];
        int offset = 0;
        for (BenchmarkResult.Trial trial : trials) {
            long[] values = intervals ? trial.rawIntervalsNanos : trial.rawCpuNanos;
            System.arraycopy(values, 0, out, offset, values.length);
            offset += values.length;
        }
        return out;
    }

    public static long[] concatenateGpu(List<BenchmarkResult.Trial> trials) {
        int length = trials.stream().mapToInt(trial -> trial.rawGpuNanos.length).sum();
        long[] out = new long[length];
        int offset = 0;
        for (BenchmarkResult.Trial trial : trials) {
            System.arraycopy(trial.rawGpuNanos, 0, out, offset, trial.rawGpuNanos.length);
            offset += trial.rawGpuNanos.length;
        }
        return out;
    }

    public static double mean(double[] values) {
        return values.length == 0 ? 0.0D : Arrays.stream(values).average().orElse(0.0D);
    }

    public static double standardDeviation(double[] values) {
        if (values.length < 2) return 0.0D;
        double mean = mean(values);
        double sum = 0.0D;
        for (double value : values) sum += Math.pow(value - mean, 2.0D);
        return Math.sqrt(sum / (values.length - 1));
    }

    public static double confidence95(double[] values) {
        if (values.length < 2) return 0.0D;
        double critical = BenchmarkStatistics.critical95(values.length - 1);
        return critical * standardDeviation(values) / Math.sqrt(values.length);
    }

    public static double percentChange(double baseline, double candidate) {
        return baseline == 0.0D ? 0.0D : (candidate - baseline) * 100.0D / baseline;
    }

    public static double lowerIsBetter(double baseline, double candidate) {
        return baseline == 0.0D ? 0.0D : (baseline - candidate) * 100.0D / baseline;
    }
}
