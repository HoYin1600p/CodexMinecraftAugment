package com.hoyin1600p.cma.benchmark;

import java.util.Arrays;

public record BenchmarkFrameStats(
        int frames,
        double minMs,
        double medianMs,
        double averageMs,
        double maxMs,
        double p95Ms,
        double p99Ms,
        double p999Ms,
        double standardDeviationMs,
        double averageFps,
        double onePercentLowFps,
        double pointOnePercentLowFps,
        int over16_7Ms,
        int over25Ms,
        int over33_3Ms,
        int over50Ms,
        int over100Ms
) {
    public static BenchmarkFrameStats fromNanos(long[] source) {
        if (source == null || source.length == 0) {
            return new BenchmarkFrameStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        long[] sorted = Arrays.copyOf(source, source.length);
        Arrays.sort(sorted);
        double total = 0.0D;
        int over16 = 0, over25 = 0, over33 = 0, over50 = 0, over100 = 0;
        for (long value : sorted) {
            double ms = millis(value);
            total += ms;
            if (ms > 16.7D) over16++;
            if (ms > 25.0D) over25++;
            if (ms > 33.3D) over33++;
            if (ms > 50.0D) over50++;
            if (ms > 100.0D) over100++;
        }
        double average = total / sorted.length;
        double squared = 0.0D;
        for (long value : sorted) {
            double difference = millis(value) - average;
            squared += difference * difference;
        }
        return new BenchmarkFrameStats(
                sorted.length,
                millis(sorted[0]), percentile(sorted, 0.50D), average,
                millis(sorted[sorted.length - 1]), percentile(sorted, 0.95D),
                percentile(sorted, 0.99D), percentile(sorted, 0.999D),
                Math.sqrt(squared / sorted.length), fps(average),
                lowFps(sorted, 0.01D), lowFps(sorted, 0.001D),
                over16, over25, over33, over50, over100
        );
    }

    private static double percentile(long[] sorted, double percentile) {
        int index = (int) Math.ceil(percentile * sorted.length) - 1;
        return millis(sorted[Math.max(0, Math.min(index, sorted.length - 1))]);
    }

    private static double lowFps(long[] sorted, double fraction) {
        int count = Math.max(1, (int) Math.ceil(sorted.length * fraction));
        double total = 0.0D;
        for (int index = sorted.length - count; index < sorted.length; index++) total += millis(sorted[index]);
        return fps(total / count);
    }

    private static double millis(long nanos) {
        return nanos / 1_000_000.0D;
    }

    private static double fps(double milliseconds) {
        return milliseconds <= 0.0D ? 0.0D : 1000.0D / milliseconds;
    }
}
