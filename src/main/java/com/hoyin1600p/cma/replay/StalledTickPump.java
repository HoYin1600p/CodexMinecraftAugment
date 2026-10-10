package com.hoyin1600p.cma.replay;

import java.util.concurrent.TimeUnit;

/**
 * Decides when CMA's client-tick work must run from the render loop. A paused ReplayMod replay sets the client timer's
 * tick length to infinity, so Minecraft runs no client ticks and the action queue would never advance. Once a replay
 * is active and no client tick has run for {@link #STALL_NANOS}, a synthetic tick is due at most every
 * {@link #INTERVAL_NANOS} until real ticks resume.
 */
public final class StalledTickPump {
    static final long STALL_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
    static final long INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

    private long lastTickNanos;
    private long lastPumpNanos;
    private boolean seenTick;
    private boolean pumping;

    public void clientTicked(long nowNanos) {
        lastTickNanos = nowNanos;
        seenTick = true;
        pumping = false;
    }

    /** Returns true when the caller should run one synthetic client tick now. */
    public boolean shouldPump(long nowNanos, boolean replayActive) {
        if (!seenTick || !replayActive || nowNanos - lastTickNanos < STALL_NANOS) {
            pumping = false;
            return false;
        }
        if (pumping && nowNanos - lastPumpNanos < INTERVAL_NANOS) {
            return false;
        }
        pumping = true;
        lastPumpNanos = nowNanos;
        return true;
    }

    /** True while ticks are stalled in a replay and synthetic ticks are being run. */
    public boolean pumping() {
        return pumping;
    }

    /** True when no real client tick has run for the stall threshold; cheap enough to call every frame. */
    public boolean stalled(long nowNanos) {
        return seenTick && nowNanos - lastTickNanos >= STALL_NANOS;
    }
}
