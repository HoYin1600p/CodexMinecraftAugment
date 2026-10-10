package com.hoyin1600p.cma.replay;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StalledTickPumpTest {
    private static long millis(long value) {
        return TimeUnit.MILLISECONDS.toNanos(value);
    }

    @Test
    void neverPumpsOutsideAReplayOrBeforeTheFirstRealTick() {
        StalledTickPump pump = new StalledTickPump();
        assertFalse(pump.shouldPump(millis(10_000), true));
        pump.clientTicked(millis(0));
        assertFalse(pump.shouldPump(millis(10_000), false));
        assertFalse(pump.pumping());
    }

    @Test
    void pumpsAtTwentyHertzOnceTicksStallInAReplay() {
        StalledTickPump pump = new StalledTickPump();
        pump.clientTicked(millis(0));
        assertFalse(pump.shouldPump(millis(249), true));
        assertTrue(pump.stalled(millis(250)));
        assertTrue(pump.shouldPump(millis(250), true));
        assertTrue(pump.pumping());
        assertFalse(pump.shouldPump(millis(280), true));
        assertTrue(pump.shouldPump(millis(300), true));
    }

    @Test
    void stopsAsSoonAsRealTicksResumeOrTheReplayCloses() {
        StalledTickPump pump = new StalledTickPump();
        pump.clientTicked(millis(0));
        assertTrue(pump.shouldPump(millis(400), true));
        pump.clientTicked(millis(410));
        assertFalse(pump.pumping());
        assertFalse(pump.shouldPump(millis(420), true));
        assertTrue(pump.shouldPump(millis(700), true));
        assertFalse(pump.shouldPump(millis(760), false));
        assertFalse(pump.pumping());
    }
}
