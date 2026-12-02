package com.hoyin1600p.cma.edition.screens;

import org.junit.jupiter.api.Test;

import static com.hoyin1600p.cma.edition.screens.RespawnPolicy.Decision.ALREADY_ALIVE;
import static com.hoyin1600p.cma.edition.screens.RespawnPolicy.Decision.NO_DEATH_SCREEN;
import static com.hoyin1600p.cma.edition.screens.RespawnPolicy.Decision.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RespawnPolicyTest {
    @Test
    void aLivingPlayerIsASuccessOnTheFirstTick() {
        assertEquals(ALREADY_ALIVE, RespawnPolicy.withoutDeathScreen(true, 1, 0));
    }

    @Test
    void aLivingPlayerWaitsForAKillThatIsAboutToLand() {
        assertEquals(WAIT, RespawnPolicy.withoutDeathScreen(true, 40, 40));
        assertEquals(ALREADY_ALIVE, RespawnPolicy.withoutDeathScreen(true, 41, 40));
    }

    @Test
    void aDeadPlayerWaitsForTheDeathScreenBeforeFailing() {
        assertEquals(WAIT, RespawnPolicy.withoutDeathScreen(false, RespawnPolicy.DEATH_SCREEN_TICKS - 1, 0));
        assertEquals(NO_DEATH_SCREEN, RespawnPolicy.withoutDeathScreen(false, RespawnPolicy.DEATH_SCREEN_TICKS, 0));
    }

    @Test
    void theDeathWaitIsBounded() {
        assertEquals(0, RespawnPolicy.deathWait(-5));
        assertEquals(RespawnPolicy.MAXIMUM_DEATH_WAIT_TICKS, RespawnPolicy.deathWait(5000));
    }
}
