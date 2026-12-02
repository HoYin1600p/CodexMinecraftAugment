package com.hoyin1600p.cma.control;

/**
 * Decides when a {@code move} has to stop instead of steering on: the player left the world, died or changed
 * dimension (a portal crossing makes the target coordinates mean somewhere else), stopped getting closer, or ran far
 * over the time the distance needs. Pure logic, one {@link #check} per tick.
 */
public final class MoveProgress {
    // the closest distance so far must improve by this much within STALL_TICKS
    static final double MIN_PROGRESS_BLOCKS = 0.05D;
    static final int STALL_TICKS = 40;
    static final int EXTRA_TICKS = 100;

    public record Stop(String reason, String message) {
    }

    private final int tickBudget;
    private double closest;
    private int ticksSinceProgress;
    private int elapsedTicks;

    public MoveProgress(double startDistance, double blocksPerTick) {
        this.closest = startDistance;
        double budget = Math.ceil(Math.max(0.0D, startDistance) / Math.max(0.005D, blocksPerTick)) * 2.0D + EXTRA_TICKS;
        this.tickBudget = (int) Math.min((double) Integer.MAX_VALUE, budget);
    }

    public Stop check(boolean inWorld, boolean dead, String startDimension, String dimension, double remaining) {
        elapsedTicks++;
        if (!inWorld) {
            return new Stop("left_world", "The player left the world during the move");
        }
        if (dead) {
            return new Stop("died", "The player died during the move");
        }
        if (!startDimension.equals(dimension)) {
            return new Stop("dimension_changed",
                    "The player changed dimension (" + startDimension + " to " + dimension + "), so the target no longer applies");
        }
        if (remaining < closest - MIN_PROGRESS_BLOCKS) {
            closest = remaining;
            ticksSinceProgress = 0;
        }
        else if (++ticksSinceProgress >= STALL_TICKS) {
            return new Stop("stalled", String.format(java.util.Locale.ROOT,
                    "The player stopped getting closer %.2f blocks from the target (blocked, pushed back or falling)", remaining));
        }
        if (elapsedTicks > tickBudget) {
            return new Stop("timed_out", "The move took more than " + tickBudget + " ticks");
        }
        return null;
    }

    public int elapsedTicks() {
        return elapsedTicks;
    }

    int tickBudget() {
        return tickBudget;
    }
}
