package com.hoyin1600p.cma.control;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class FrameMonitor {
    private static final int HISTORY_SIZE = 2400;

    private long windowStartedNanos = System.nanoTime();
    private long previousFrameNanos;
    private int windowFrames;
    private double framesPerSecond;
    private double lastFrameMilliseconds;
    private double worstFrameMilliseconds;
    private final double[] history = new double[HISTORY_SIZE];
    private int historyCursor;
    private int historyCount;
    private long totalFrames;
    private long hitchCount;
    private String lastHitchAt = "";
    private double lastHitchMilliseconds;

    public synchronized void frameRendered() {
        long now = System.nanoTime();
        if (previousFrameNanos != 0L) {
            lastFrameMilliseconds = (now - previousFrameNanos) / 1_000_000.0D;
            worstFrameMilliseconds = Math.max(worstFrameMilliseconds, lastFrameMilliseconds);
            history[historyCursor] = lastFrameMilliseconds;
            historyCursor = (historyCursor + 1) % history.length;
            historyCount = Math.min(historyCount + 1, history.length);
            if (lastFrameMilliseconds >= 50.0D) {
                hitchCount++;
                lastHitchAt = Instant.now().toString();
                lastHitchMilliseconds = lastFrameMilliseconds;
            }
        }
        previousFrameNanos = now;
        windowFrames++;
        totalFrames++;

        long elapsed = now - windowStartedNanos;
        if (elapsed >= 1_000_000_000L) {
            framesPerSecond = windowFrames * 1_000_000_000.0D / elapsed;
            windowFrames = 0;
            windowStartedNanos = now;
        }
    }

    public synchronized Snapshot snapshot() {
        double[] sorted = historyValues();
        Arrays.sort(sorted);
        return new Snapshot(
                framesPerSecond,
                lastFrameMilliseconds,
                worstFrameMilliseconds,
                percentile(sorted, 0.50D),
                percentile(sorted, 0.95D),
                percentile(sorted, 0.99D),
                historyCount,
                totalFrames,
                hitchCount,
                lastHitchAt,
                lastHitchMilliseconds
        );
    }

    public synchronized List<Double> recentFrameTimes(int limit) {
        int count = Math.max(0, Math.min(limit, historyCount));
        List<Double> values = new ArrayList<>(count);
        int start = Math.floorMod(historyCursor - count, history.length);
        for (int index = 0; index < count; index++) {
            values.add(history[(start + index) % history.length]);
        }
        return Collections.unmodifiableList(values);
    }

    public synchronized HitchState hitchState() {
        return new HitchState(hitchCount, lastHitchAt, lastHitchMilliseconds);
    }

    public synchronized double lastFrameMilliseconds() {
        return lastFrameMilliseconds;
    }

    public synchronized void resetWorstFrame() {
        worstFrameMilliseconds = 0.0D;
        hitchCount = 0L;
        lastHitchAt = "";
        lastHitchMilliseconds = 0.0D;
    }

    private double[] historyValues() {
        double[] values = new double[historyCount];
        int start = Math.floorMod(historyCursor - historyCount, history.length);
        for (int index = 0; index < historyCount; index++) {
            values[index] = history[(start + index) % history.length];
        }
        return values;
    }

    private static double percentile(double[] sorted, double percentile) {
        if (sorted.length == 0) {
            return 0.0D;
        }
        int index = (int) Math.ceil(percentile * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
    }

    public record Snapshot(
            double framesPerSecond,
            double lastFrameMilliseconds,
            double worstFrameMilliseconds,
            double medianFrameMilliseconds,
            double p95FrameMilliseconds,
            double p99FrameMilliseconds,
            int retainedSamples,
            long totalFrames,
            long hitchCount,
            String lastHitchAt,
            double lastHitchMilliseconds
    ) {
    }

    public record HitchState(long hitchCount, String lastHitchAt, double lastHitchMilliseconds) {
    }
}
