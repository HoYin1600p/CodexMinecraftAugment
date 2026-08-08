package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyntheticScreenModifiersTest {
    @Test
    void scopesAndRestoresSyntheticModifiers() {
        assertFalse(SyntheticScreenModifiers.shiftDown());
        assertFalse(SyntheticScreenModifiers.controlDown());

        boolean nested = SyntheticScreenModifiers.withModifiers(SyntheticScreenModifiers.SHIFT, () -> {
            assertTrue(SyntheticScreenModifiers.shiftDown());
            assertFalse(SyntheticScreenModifiers.controlDown());
            return SyntheticScreenModifiers.withModifiers(SyntheticScreenModifiers.CONTROL, () ->
                    SyntheticScreenModifiers.shiftDown() && SyntheticScreenModifiers.controlDown());
        });

        assertTrue(nested);
        assertFalse(SyntheticScreenModifiers.shiftDown());
        assertFalse(SyntheticScreenModifiers.controlDown());
    }

    @Test
    void restoresStateAfterFailureAndRejectsUnknownBits() {
        assertThrows(IllegalStateException.class, () -> SyntheticScreenModifiers.withModifiers(
                SyntheticScreenModifiers.ALT,
                () -> {
                    assertTrue(SyntheticScreenModifiers.altDown());
                    throw new IllegalStateException("expected");
                }
        ));
        assertFalse(SyntheticScreenModifiers.altDown());
        assertThrows(IllegalArgumentException.class,
                () -> SyntheticScreenModifiers.withModifiers(0x10, () -> true));
    }
}
