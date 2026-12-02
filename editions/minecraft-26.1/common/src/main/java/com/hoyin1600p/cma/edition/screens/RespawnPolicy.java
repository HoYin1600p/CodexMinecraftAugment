package com.hoyin1600p.cma.edition.screens;

/**
 * What {@code screen.respawn} does while no death screen is open, as on the Forge edition: a living player is a
 * success once {@code waitForDeathTicks} have passed (a kill about to land gets that long), and a dead player waits
 * {@link #DEATH_SCREEN_TICKS} for the death screen before the action fails.
 */
public final class RespawnPolicy {
    public static final int DEATH_SCREEN_TICKS = 60;
    public static final int MAXIMUM_DEATH_WAIT_TICKS = 1200;

    public enum Decision { ALREADY_ALIVE, WAIT, NO_DEATH_SCREEN }

    private RespawnPolicy() {
    }

    public static int deathWait(int requestedTicks) {
        return Math.max(0, Math.min(MAXIMUM_DEATH_WAIT_TICKS, requestedTicks));
    }

    /** {@code elapsedTicks} counts this tick, starting at 1. */
    public static Decision withoutDeathScreen(boolean alive, int elapsedTicks, int deathWaitTicks) {
        if (alive && elapsedTicks > deathWaitTicks) {
            return Decision.ALREADY_ALIVE;
        }
        if (alive || elapsedTicks < DEATH_SCREEN_TICKS) {
            return Decision.WAIT;
        }
        return Decision.NO_DEATH_SCREEN;
    }
}
