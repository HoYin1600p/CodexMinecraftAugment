package com.hoyin1600p.cma.edition.baritone;

/**
 * Pure Java 17 state machine for Baritone navigation fallback radius progression and timeout checks.
 * Matches the root Forge edition's {@code baritone.goto} progression semantics.
 */
public final class NavigationFallback {
    public static final int MAX_RADIUS = 128;

    public enum Decision {
        CONTINUE,
        ARRIVED,
        EXPAND_RADIUS,
        UNREACHABLE,
        TIMED_OUT
    }

    private final int requestedRadius;
    private final int maximumFallbackRadius;
    private final int timeoutTicks;
    private int activeRadius;
    private int elapsedTicks;

    public NavigationFallback(int requestedRadius, int maximumFallbackRadius, int timeoutTicks) {
        if (requestedRadius < 0) {
            throw new IllegalArgumentException("Radius must not be negative");
        }
        if (maximumFallbackRadius < requestedRadius || maximumFallbackRadius > MAX_RADIUS) {
            throw new IllegalArgumentException("maximumFallbackRadius must be between radius and " + MAX_RADIUS);
        }
        if (timeoutTicks < 1) {
            throw new IllegalArgumentException("timeoutTicks must be positive");
        }
        this.requestedRadius = requestedRadius;
        this.maximumFallbackRadius = maximumFallbackRadius;
        this.timeoutTicks = timeoutTicks;
        this.activeRadius = requestedRadius;
    }

    /** Advances one client tick and returns the next navigation decision. */
    public Decision tick(boolean inGoal, boolean goalActive, boolean calculating, boolean hasPath) {
        elapsedTicks++;
        if (elapsedTicks > timeoutTicks) {
            return Decision.TIMED_OUT;
        }
        if (inGoal) {
            return Decision.ARRIVED;
        }
        if (elapsedTicks > 2 && !goalActive && !calculating && !hasPath) {
            if (activeRadius < maximumFallbackRadius) {
                activeRadius++;
                return Decision.EXPAND_RADIUS;
            }
            return Decision.UNREACHABLE;
        }
        return Decision.CONTINUE;
    }

    public int requestedRadius() {
        return requestedRadius;
    }

    public int maximumFallbackRadius() {
        return maximumFallbackRadius;
    }

    public int timeoutTicks() {
        return timeoutTicks;
    }

    public int activeRadius() {
        return activeRadius;
    }

    public int elapsedTicks() {
        return elapsedTicks;
    }

    public boolean fallbackUsed() {
        return activeRadius != requestedRadius;
    }
}
