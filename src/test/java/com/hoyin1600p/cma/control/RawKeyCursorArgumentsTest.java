package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.api.ActionExecution;
import com.hoyin1600p.cma.api.ActionOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RawKeyCursorArgumentsTest {
    @AfterEach
    void clearHoverLease() {
        RenderHoverLease.clear();
    }
    @Test
    void cursorCoordinatesComeAsAPair() {
        assertThrows(IllegalArgumentException.class, () -> RawKeyActions.press("LEFT_ALT", "", 10, 0, 100.0, null));
        assertThrows(IllegalArgumentException.class, () -> RawKeyActions.press("LEFT_ALT", "", 10, 0, null, 100.0));
    }

    @Test
    void cursorCoordinatesMustBeFiniteAndNotNegative() {
        assertThrows(IllegalArgumentException.class, () -> RawKeyActions.press("LEFT_ALT", "", 10, 0, -1.0, 5.0));
        assertThrows(IllegalArgumentException.class, () -> RawKeyActions.press("LEFT_ALT", "", 10, 0, Double.NaN, 5.0));
    }

    @Test
    void aHoldWithoutCursorStaysValid() {
        assertDoesNotThrow(() -> RawKeyActions.press("LEFT_ALT", "", 10, 0, null, null));
    }

    @Test
    void failedCursorAcquireDoesNotTriggerStrayReleaseOnCancel() {
        AtomicInteger presses = new AtomicInteger();
        AtomicInteger releases = new AtomicInteger();
        ActionExecution execution = RawKeyActions.execution(
                2,
                true,
                (ctx, valid) -> {
                    throw new IllegalArgumentException("Cursor point out of bounds");
                },
                ctx -> presses.incrementAndGet(),
                ctx -> releases.incrementAndGet(),
                ctx -> ActionOutcome.success("done")
        );

        assertThrows(IllegalArgumentException.class, () -> execution.tick(null));
        execution.cancel(null);

        assertEquals(0, presses.get());
        assertEquals(0, releases.get());
    }

    @Test
    void successfulCursorAcquirePressesAndReleasesCleanlyOnCancel() throws Exception {
        AtomicInteger presses = new AtomicInteger();
        AtomicInteger releases = new AtomicInteger();
        ActionExecution execution = RawKeyActions.execution(
                5,
                true,
                (ctx, valid) -> RenderHoverLease.acquire(0, 10.0, 20.0, valid),
                ctx -> presses.incrementAndGet(),
                ctx -> releases.incrementAndGet(),
                ctx -> ActionOutcome.success("done")
        );

        assertNull(execution.tick(null));
        assertEquals(1, presses.get());
        assertEquals(10.0, RenderHoverLease.mouseX());

        execution.cancel(null);

        assertEquals(1, releases.get());
        assertNull(RenderHoverLease.mouseX());
    }
}
