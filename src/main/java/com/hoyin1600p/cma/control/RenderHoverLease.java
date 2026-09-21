package com.hoyin1600p.cma.control;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One bounded, render-thread-owned override; never changes native OS input. */
public final class RenderHoverLease implements AutoCloseable {
    private static volatile RenderHoverLease active;
    private final Thread owner = Thread.currentThread();
    private final BooleanSupplier valid;
    private final LongSupplier clock;
    private final long deadline;
    private final int mask;
    private final double x, y;

    private RenderHoverLease(int mask, double x, double y, BooleanSupplier valid, LongSupplier clock, long duration) {
        this.mask = mask; this.x = x; this.y = y; this.valid = valid; this.clock = clock;
        this.deadline = clock.getAsLong() + duration;
    }

    public static synchronized RenderHoverLease acquire(int mask, double x, double y, BooleanSupplier valid) {
        return acquire(mask, x, y, valid, System::nanoTime, 10_000_000_000L);
    }

    static synchronized RenderHoverLease acquire(int mask, double x, double y, BooleanSupplier valid, LongSupplier clock, long duration) {
        if (mask < 0 || mask > 7 || !Double.isFinite(x) || !Double.isFinite(y) || duration <= 0) {
            throw new IllegalArgumentException("Invalid render hover lease");
        }
        if (active != null) throw new IllegalStateException("Another hover capture owns rendering");
        active = new RenderHoverLease(mask, x, y, valid, clock, duration);
        return active;
    }

    private boolean usable() {
        if (owner != Thread.currentThread()) return false;
        try {
            if (clock.getAsLong() - deadline >= 0 || !valid.getAsBoolean()) { close(); return false; }
        } catch (RuntimeException exception) { close(); return false; }
        return true;
    }

    public boolean valid() { return active == this && usable(); }
    public static boolean hasOverride() { RenderHoverLease lease = active; return lease != null && lease.usable(); }
    public static int modifiers() { RenderHoverLease lease = active; return lease != null && lease.usable() ? lease.mask : 0; }
    public static Double mouseX() { RenderHoverLease lease = active; return lease != null && lease.usable() ? lease.x : null; }
    public static Double mouseY() { RenderHoverLease lease = active; return lease != null && lease.usable() ? lease.y : null; }
    public static synchronized void clear() { active = null; }
    @Override public synchronized void close() { synchronized (RenderHoverLease.class) { if (active == this) active = null; } }
}
