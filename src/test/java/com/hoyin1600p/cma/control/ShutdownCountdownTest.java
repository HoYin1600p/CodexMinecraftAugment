package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShutdownCountdownTest {
    @Test void acknowledgesBeforeStoppingAndFiresOnlyOnce() {
        ShutdownCountdown countdown = new ShutdownCountdown();
        assertFalse(countdown.poll(0, false));
        countdown.arm(10);
        assertFalse(countdown.poll(2_000_000_009L, false));
        assertTrue(countdown.poll(2_000_000_010L, false));
        assertFalse(countdown.poll(3_000_000_000L, false));
    }

    @Test void emergencyResetAndNewWorldCancelShutdown() {
        ShutdownCountdown countdown = new ShutdownCountdown();
        countdown.arm(0);
        countdown.cancel();
        assertFalse(countdown.poll(3_000_000_000L, false));
        countdown.arm(0);
        assertFalse(countdown.poll(1, true));
        assertFalse(countdown.poll(3_000_000_000L, false));
    }

    @Test void handlesMonotonicClockWraparound() {
        ShutdownCountdown countdown = new ShutdownCountdown();
        long now = Long.MAX_VALUE - 5;
        countdown.arm(now);
        assertFalse(countdown.poll(now + 1_000_000_000L, false));
        assertTrue(countdown.poll(now + 2_000_000_000L, false));
    }
}
