package com.hoyin1600p.cma.edition.diagnostic;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Bounded frame-interval history with the Forge snapshot field names. */
public final class FrameMetrics {
    private final double[] history = new double[2400];
    private int cursor;
    private int count;
    private long windowStarted = System.nanoTime();
    private long previous;
    private int windowFrames;
    private long totalFrames;
    private double fps;
    private double last;
    private double worst;
    private long hitchCount;
    private String lastHitchAt = "";
    private double lastHitchMilliseconds;

    public synchronized void frameRendered() {
        frameRendered(System.nanoTime());
    }

    synchronized void frameRendered(long now) {
        if (previous != 0) {
            last = Math.max(0, now - previous) / 1_000_000.0;
            worst = Math.max(worst, last);
            history[cursor] = last;
            cursor = (cursor + 1) % history.length;
            count = Math.min(count + 1, history.length);
            if (last >= 50) {
                hitchCount++;
                lastHitchAt = Instant.now().toString();
                lastHitchMilliseconds = last;
            }
        }
        previous = now;
        totalFrames++;
        windowFrames++;
        long elapsed = now - windowStarted;
        if (elapsed >= 1_000_000_000L) {
            fps = windowFrames * 1_000_000_000.0 / elapsed;
            windowFrames = 0;
            windowStarted = now;
        }
    }

    public synchronized List<Double> recentFrameTimes(int limit) {
        int samples = Math.max(0, Math.min(limit, count));
        List<Double> result = new ArrayList<>(samples);
        int start = Math.floorMod(cursor - samples, history.length);
        for (int index = 0; index < samples; index++) result.add(history[(start + index) % history.length]);
        return List.copyOf(result);
    }

    public synchronized Snapshot snapshot() {
        double[] sorted = new double[count];
        int start = Math.floorMod(cursor - count, history.length);
        for (int index = 0; index < count; index++) sorted[index] = history[(start + index) % history.length];
        Arrays.sort(sorted);
        return new Snapshot(fps, last, worst, percentile(sorted, 0.50), percentile(sorted, 0.95),
                percentile(sorted, 0.99), count, totalFrames, hitchCount, lastHitchAt, lastHitchMilliseconds);
    }

    private static double percentile(double[] sorted, double value) {
        return sorted.length == 0 ? 0 : sorted[Math.max(0, Math.min(sorted.length - 1, (int) Math.ceil(value * sorted.length) - 1))];
    }

    public record Snapshot(double framesPerSecond, double lastFrameMilliseconds, double worstFrameMilliseconds,
                           double medianFrameMilliseconds, double p95FrameMilliseconds, double p99FrameMilliseconds,
                           int retainedSamples, long totalFrames, long hitchCount, String lastHitchAt,
                           double lastHitchMilliseconds) { }
}
