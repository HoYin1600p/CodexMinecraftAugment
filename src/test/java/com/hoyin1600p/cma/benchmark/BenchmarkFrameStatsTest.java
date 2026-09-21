package com.hoyin1600p.cma.benchmark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class BenchmarkFrameStatsTest {
    @Test
    void calculatesFramePercentilesAndLowFpsFromPrimitiveSamples() {
        long[] frames = {
                10_000_000L, 10_000_000L, 10_000_000L, 10_000_000L,
                20_000_000L, 30_000_000L, 40_000_000L, 50_000_000L,
                100_000_000L, 200_000_000L
        };

        BenchmarkFrameStats stats = BenchmarkFrameStats.fromNanos(frames);

        assertEquals(10, stats.frames());
        assertEquals(10.0D, stats.minMs(), 0.0001D);
        assertEquals(20.0D, stats.medianMs(), 0.0001D);
        assertEquals(48.0D, stats.averageMs(), 0.0001D);
        assertEquals(200.0D, stats.p99Ms(), 0.0001D);
        assertEquals(5.0D, stats.onePercentLowFps(), 0.0001D);
        assertEquals(6, stats.over16_7Ms());
        assertEquals(4, stats.over33_3Ms());
        assertEquals(2, stats.over50Ms());
    }

    @Test
    void emptySeriesProducesZeroedStats() {
        BenchmarkFrameStats stats = BenchmarkFrameStats.fromNanos(new long[0]);
        assertEquals(0, stats.frames());
        assertEquals(0.0D, stats.averageFps());
    }
}
