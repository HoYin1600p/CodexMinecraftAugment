package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class BenchmarkAggregationTest {
    @Test
    void aggregatesCompletedTrialsAndSkipsIncompleteOrEmptyOnes() {
        BenchmarkResult.Trial disabled = trial("vro-disabled", false, true,
                new long[]{20_000_000L, 20_000_000L}, new long[]{8_000_000L, 8_000_000L},
                new long[]{10_000_000L}, 2L, 40L);
        BenchmarkResult.Trial enabled = trial("vro-enabled", true, true,
                new long[]{10_000_000L, 10_000_000L}, new long[]{4_000_000L, 4_000_000L},
                new long[]{5_000_000L}, 1L, 20L);
        BenchmarkResult.Trial incomplete = trial("vro-enabled", true, false,
                new long[]{50_000_000L}, new long[]{25_000_000L}, new long[0], 9L, 90L);

        List<BenchmarkResult.Condition> conditions = BenchmarkAggregation.aggregateConditions(
                List.of(disabled, enabled, incomplete)
        );
        assertEquals(2, conditions.size());
        assertEquals("vro-disabled", conditions.get(0).condition);
        assertEquals(1, conditions.get(0).trials);
        assertEquals(50.0D, conditions.get(0).frameIntervals.averageFps(), 1e-6);
        assertEquals(1, conditions.get(1).trials);
        assertEquals(100.0D, conditions.get(1).frameIntervals.averageFps(), 1e-6);
        assertEquals(1L, conditions.get(1).gcDelta.count());
        assertEquals(20L, conditions.get(1).gcDelta.timeMs());

        BenchmarkResult.Comparison comparison = BenchmarkAggregation.comparison(conditions);
        assertNotNull(comparison);
        assertEquals(50.0D, comparison.averageFpsDelta, 1e-6);
        assertEquals(100.0D, comparison.averageFpsDeltaPercent, 1e-6);
        assertEquals(50.0D, comparison.frameP99ImprovementPercent, 1e-6);
        assertEquals(50.0D, comparison.clientCpuAverageImprovementPercent, 1e-6);
        assertEquals(50.0D, comparison.gcTimeImprovementPercent, 1e-6);
        assertNull(BenchmarkAggregation.comparison(List.of(conditions.get(0))));
    }

    @Test
    void concatenatesSeriesAndComputesSummaryMath() {
        BenchmarkResult.Trial a = trial("std", null, true,
                new long[]{10_000_000L}, new long[]{4_000_000L}, new long[]{3_000_000L}, 0L, 0L);
        BenchmarkResult.Trial b = trial("std", null, true,
                new long[]{20_000_000L, 30_000_000L}, new long[]{5_000_000L, 6_000_000L}, new long[]{7_000_000L}, 0L, 0L);

        assertArrayEquals(new long[]{10_000_000L, 20_000_000L, 30_000_000L},
                BenchmarkAggregation.concatenate(List.of(a, b), true));
        assertArrayEquals(new long[]{4_000_000L, 5_000_000L, 6_000_000L},
                BenchmarkAggregation.concatenate(List.of(a, b), false));
        assertArrayEquals(new long[]{3_000_000L, 7_000_000L},
                BenchmarkAggregation.concatenateGpu(List.of(a, b)));

        assertEquals(0.0D, BenchmarkAggregation.mean(new double[0]), 1e-9);
        assertEquals(20.0D, BenchmarkAggregation.mean(new double[]{10.0D, 20.0D, 30.0D}), 1e-9);
        assertEquals(10.0D, BenchmarkAggregation.standardDeviation(new double[]{10.0D, 20.0D, 30.0D}), 1e-9);
        assertEquals(0.0D, BenchmarkAggregation.confidence95(new double[]{10.0D}), 1e-9);
        assertEquals(2.5705818356D * Math.sqrt(80.0D) / Math.sqrt(6.0D),
                BenchmarkAggregation.confidence95(new double[]{10.0D, 20.0D, 30.0D, 10.0D, 20.0D, 30.0D}),
                1e-8);
        assertEquals(25.0D, BenchmarkAggregation.percentChange(80.0D, 100.0D), 1e-9);
        assertEquals(25.0D, BenchmarkAggregation.lowerIsBetter(20.0D, 15.0D), 1e-9);
    }

    private static BenchmarkResult.Trial trial(
            String condition, Boolean vroEnabled, boolean completed,
            long[] intervals, long[] cpu, long[] gpu, long gcCount, long gcTime
    ) {
        BenchmarkResult.Trial trial = new BenchmarkResult.Trial();
        trial.condition = condition;
        trial.vroOptimizationsEnabled = vroEnabled;
        trial.completedRoute = completed;
        trial.rawIntervalsNanos = intervals;
        trial.rawCpuNanos = cpu;
        trial.rawGpuNanos = gpu;
        trial.frameIntervals = BenchmarkFrameStats.fromNanos(intervals);
        trial.clientCpu = BenchmarkFrameStats.fromNanos(cpu);
        trial.gpuFrame = BenchmarkFrameStats.fromNanos(gpu);
        trial.gcDelta = new BenchmarkResult.GcSnapshot(gcCount, gcTime);
        return trial;
    }
}
