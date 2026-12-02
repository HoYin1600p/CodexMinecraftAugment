package com.hoyin1600p.cma.screen;

import com.hoyin1600p.cma.screen.ScreenActions.RespawnTracker;
import com.hoyin1600p.cma.screen.ScreenActions.RespawnTracker.Decision;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ScreenActionsRespawnTest {
    @Test
    void delayedDeathStillGetsFullIndependentPhaseBudgets() {
        RespawnTracker tracker = new RespawnTracker(200);

        // Alive for 100 ticks while waiting for death
        for (int tick = 0; tick < 100; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(true, false, false, true));
        }
        // Dead for 50 ticks before DeathScreen opens (budget: 60)
        for (int tick = 0; tick < 50; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, false, false, false));
        }
        // DeathScreen open for 25 ticks while Respawn button is inactive (budget: 60)
        for (int tick = 0; tick < 25; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, true, false, false));
        }
        // Respawn button becomes active -> press it
        assertEquals(Decision.PRESS_RESPAWN, tracker.tick(false, true, true, false));
        // Post-press respawn takes 150 ticks (budget: 200)
        for (int tick = 0; tick < 150; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, true, true, false));
        }
        assertEquals(Decision.RESPAWNED, tracker.tick(true, false, false, true));
        assertEquals(327, tracker.totalTicks());
    }

    @Test
    void deadPhaseTimesOutAfterSixtyDeadTicksRegardlessOfPriorWait() {
        RespawnTracker tracker = new RespawnTracker(200);
        for (int tick = 0; tick < 100; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(true, false, false, true));
        }
        for (int tick = 0; tick < 59; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, false, false, false));
        }
        assertEquals(Decision.NO_DEATH_SCREEN, tracker.tick(false, false, false, false));
        assertEquals(160, tracker.totalTicks());
    }

    @Test
    void deathScreenPhaseTimesOutAfterSixtyScreenTicksRegardlessOfPriorPhases() {
        RespawnTracker tracker = new RespawnTracker(200);
        for (int tick = 0; tick < 100; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(true, false, false, true));
        }
        for (int tick = 0; tick < 30; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, false, false, false));
        }
        for (int tick = 0; tick < 59; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, true, false, false));
        }
        assertEquals(Decision.NO_ACTIVE_BUTTON, tracker.tick(false, true, false, false));
        assertEquals(190, tracker.totalTicks());
    }

    @Test
    void postPressPhaseTimesOutAfterTwoHundredTicksRegardlessOfPriorPhases() {
        RespawnTracker tracker = new RespawnTracker(200);
        for (int tick = 0; tick < 100; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(true, false, false, true));
        }
        for (int tick = 0; tick < 30; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, false, false, false));
        }
        for (int tick = 0; tick < 29; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, true, false, false));
        }
        assertEquals(Decision.PRESS_RESPAWN, tracker.tick(false, true, true, false));
        for (int tick = 0; tick < 199; tick++) {
            assertEquals(Decision.WAIT, tracker.tick(false, true, true, false));
        }
        assertEquals(Decision.RESPAWN_TIMEOUT, tracker.tick(false, true, true, false));
        assertEquals(360, tracker.totalTicks());
    }

    @Test
    void livingPlayerCompletesAsAlreadyAliveOnceDeathWaitExpires() {
        RespawnTracker immediate = new RespawnTracker(0);
        assertEquals(Decision.ALREADY_ALIVE, immediate.tick(true, false, false, true));
        assertEquals(1, immediate.totalTicks());

        RespawnTracker waiting = new RespawnTracker(5);
        for (int tick = 0; tick < 5; tick++) {
            assertEquals(Decision.WAIT, waiting.tick(true, false, false, true));
        }
        assertEquals(Decision.ALREADY_ALIVE, waiting.tick(true, false, false, true));
        assertEquals(6, waiting.totalTicks());
    }
}
