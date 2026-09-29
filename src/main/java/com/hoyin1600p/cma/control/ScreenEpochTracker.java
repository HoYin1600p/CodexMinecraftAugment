package com.hoyin1600p.cma.control;

import java.util.Arrays;

/** Monotonic screen epoch: any screen, overlay or GUI/window size change advances it. */
public final class ScreenEpochTracker {
    private Object screen, overlay;
    private int[] size;
    private long epoch;

    public synchronized long observe(Object screen, Object overlay, int... size) {
        if (this.size == null || screen != this.screen || overlay != this.overlay || !Arrays.equals(size, this.size)) {
            this.screen = screen; this.overlay = overlay; this.size = size.clone(); epoch++;
        }
        return epoch;
    }

    public synchronized long epoch() { return epoch; }

    /** Rejects an action whose expected epoch is not the freshly observed one. */
    public static void requireCurrent(long expected, long actual) {
        if (expected != actual) {
            throw new IllegalStateException("Stale screen epoch " + expected + " (current " + actual
                    + "); read screenEpoch again from screen.inspect, state.full or observe.status before acting");
        }
    }
}
