package com.hoyin1600p.cma.control;

public final class FrameMonitor {
    private long windowStartedNanos = System.nanoTime();
    private long previousFrameNanos;
    private int windowFrames;
    private double framesPerSecond;
    private double lastFrameMilliseconds;
    private double worstFrameMilliseconds;

    public synchronized void frameRendered() {
        long now = System.nanoTime();
        if (previousFrameNanos != 0L) {
            lastFrameMilliseconds = (now - previousFrameNanos) / 1_000_000.0D;
            worstFrameMilliseconds = Math.max(worstFrameMilliseconds, lastFrameMilliseconds);
        }
        previousFrameNanos = now;
        windowFrames++;

        long elapsed = now - windowStartedNanos;
        if (elapsed >= 1_000_000_000L) {
            framesPerSecond = windowFrames * 1_000_000_000.0D / elapsed;
            windowFrames = 0;
            windowStartedNanos = now;
        }
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(framesPerSecond, lastFrameMilliseconds, worstFrameMilliseconds);
    }

    public synchronized void resetWorstFrame() {
        worstFrameMilliseconds = 0.0D;
    }

    public record Snapshot(double framesPerSecond, double lastFrameMilliseconds, double worstFrameMilliseconds) {
    }
}
