package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BenchmarkAnalysisTest {
    @Test
    void comparesMatchingBaselineWithDirectionalMetrics() {
        BenchmarkResult baseline = result("factory", "flight", "route-a", 100.0D, 60.0D, 20.0D, 4.0D);
        baseline.startedAt = "before";
        BenchmarkResult current = result("factory", "flight", "route-a", 110.0D, 66.0D, 18.0D, 3.6D);

        BenchmarkResult.BaselineComparison comparison =
                BenchmarkAnalysis.compareBaseline(current, baseline, "prior.json");

        assertEquals(10.0D, comparison.averageFpsDeltaPercent, 0.0001D);
        assertEquals(10.0D, comparison.onePercentLowDeltaPercent, 0.0001D);
        assertEquals(10.0D, comparison.p99ImprovementPercent, 0.0001D);
        assertEquals(10.0D, comparison.clientCpuImprovementPercent, 0.0001D);
    }

    @Test
    void labelsMaterialBaselineGainAsImprovementAndHighVarianceAsWarning() {
        BenchmarkResult baseline = result("factory", "flight", "route-a", 100.0D, 60.0D, 20.0D, 4.0D);
        BenchmarkResult current = result("factory", "flight", "route-a", 110.0D, 66.0D, 18.0D, 3.6D);
        current.stopReason = "Completed all measured trials";
        current.conditions.get(0).trialAverageFpsMean = 110.0D;
        current.conditions.get(0).trialAverageFpsStandardDeviation = 8.0D;
        current.baselineComparison = BenchmarkAnalysis.compareBaseline(current, baseline, "prior.json");

        List<BenchmarkResult.Finding> findings = BenchmarkAnalysis.findings(current);

        assertTrue(findings.stream().anyMatch(value -> value.severity.equals("improvement")
                && value.title.contains("prior run")));
        assertTrue(findings.stream().anyMatch(value -> value.severity.equals("warning")
                && value.title.contains("variability")));
    }

    @Test
    void skipsCpuAndGpuFindingsWhenNoRenderPassSamplesExist() {
        BenchmarkResult current = result("factory", "flight", "route-a", 83.3D, 60.0D, 18.0D, 0.0D);
        current.stopReason = "Completed all measured trials";
        BenchmarkResult.Condition condition = current.conditions.get(0);
        condition.clientCpu = BenchmarkFrameStats.fromNanos(new long[0]);
        condition.gpuFrame = stats(100.0D, 80.0D, 12.0D, 10.0D);

        List<BenchmarkResult.Finding> findings = BenchmarkAnalysis.findings(current);

        assertFalse(findings.stream().anyMatch(value -> value.title.contains("Client render CPU pressure")));
        assertFalse(findings.stream().anyMatch(value -> value.title.contains("Work outside measured render CPU")));
        assertFalse(findings.stream().anyMatch(value -> value.detail.contains("GPU-bound candidate")));
        assertFalse(findings.stream().anyMatch(value -> value.detail.contains("client render-thread-bound candidate")));
        assertTrue(findings.stream().anyMatch(value -> value.title.contains("No dominant bottleneck classified")));
    }

    static BenchmarkResult result(
            String profile, String mode, String route, double fps, double onePercentLow,
            double p99, double cpuAverage
    ) {
        BenchmarkResult result = new BenchmarkResult();
        result.valid = true;
        result.profileName = profile;
        result.mode = mode;
        result.routeHashSha256 = route;
        BenchmarkResult.Condition condition = new BenchmarkResult.Condition();
        condition.condition = "standard";
        condition.trials = 1;
        condition.frameIntervals = stats(fps, onePercentLow, p99, 12.0D);
        condition.clientCpu = stats(250.0D, 200.0D, 5.0D, cpuAverage);
        condition.gcDelta = new BenchmarkResult.GcSnapshot(2L, 20L);
        result.conditions.add(condition);
        BenchmarkResult.Trial trial = new BenchmarkResult.Trial();
        trial.index = 1;
        trial.condition = "standard";
        trial.completedRoute = true;
        trial.frameIntervals = condition.frameIntervals;
        trial.clientCpu = condition.clientCpu;
        trial.gcDelta = condition.gcDelta;
        result.trials.add(trial);
        result.requestedTrials = 1;
        result.gcDelta = condition.gcDelta;
        return result;
    }

    private static BenchmarkFrameStats stats(double fps, double onePercentLow, double p99, double averageMs) {
        return new BenchmarkFrameStats(
                1000, 2.0D, 8.0D, averageMs, 40.0D, 14.0D, p99, 35.0D,
                2.0D, fps, onePercentLow, onePercentLow * 0.8D,
                10, 4, 2, 1, 0
        );
    }
}
