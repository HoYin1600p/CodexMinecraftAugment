package com.hoyin1600p.cma.edition.screens;

import java.util.Arrays;

/** Monotonic observation epoch for the screen, covering overlay and window dimensions. */
public final class ScreenEpochTracker {
    private Object screen, overlay;
    private int[] size;
    private long epoch;

    public synchronized long observe(Object screen, Object overlay, int... size) {
        if (this.size == null || this.screen != screen || this.overlay != overlay || !Arrays.equals(this.size, size)) {
            this.screen = screen;
            this.overlay = overlay;
            this.size = size.clone();
            epoch++;
        }
        return epoch;
    }

    public static void requireCurrent(long expected, long actual) {
        if (expected != actual) throw new IllegalStateException("Stale screen epoch; read screen.inspect again before acting");
    }
}
