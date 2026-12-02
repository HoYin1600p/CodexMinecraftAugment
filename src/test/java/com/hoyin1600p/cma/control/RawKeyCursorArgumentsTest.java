package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RawKeyCursorArgumentsTest {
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
}
