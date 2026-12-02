package com.hoyin1600p.cma.edition.screens;

/**
 * What {@code screen.respawn} does while no death screen is open, as on the Forge edition: a living player is a
 * success once {@code waitForDeathTicks} have passed (a kill about to land gets that long), and a dead player waits
 * {@link #DEATH_SCREEN_TICKS} for the death screen before the action fails.
 */
public final class RespawnPolicy {
    public static final int DEATH_SCREEN_TICKS = 60;
    public static final int RESPAWN_WAIT_TICKS = 200;
    public static final int MAXIMUM_DEATH_WAIT_TICKS = 1200;

    public enum Decision { ALREADY_ALIVE, WAIT, NO_DEATH_SCREEN }

    private RespawnPolicy() {
    }

    public static int deathWait(int requestedTicks) {
        return Math.max(0, Math.min(MAXIMUM_DEATH_WAIT_TICKS, requestedTicks));
    }

    /** {@code totalTicks} counts this tick starting at 1; {@code deadTicks} counts ticks spent dead without a death screen. */
    public static Decision withoutDeathScreen(boolean alive, int totalTicks, int deadTicks, int deathWaitTicks) {
        if (alive) {
            return totalTicks <= deathWaitTicks ? Decision.WAIT : Decision.ALREADY_ALIVE;
        }
        return deadTicks < DEATH_SCREEN_TICKS ? Decision.WAIT : Decision.NO_DEATH_SCREEN;
    }
}
