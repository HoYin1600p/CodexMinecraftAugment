package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("try") // scopes are held only for their close()
class SyntheticModifiersTest {
    @Test
    void restoresHoverAfterNestedClickAndReleasesOnClose() {
        assertNull(SyntheticModifiers.modifiers());
        assertFalse(SyntheticModifiers.active());
        try (var ignored = SyntheticModifiers.hover(1, 20, 30)) {
            assertEquals(1, SyntheticModifiers.modifiers());
            assertTrue(SyntheticModifiers.active());
            SyntheticModifiers.withModifiers(6, () -> {
                assertEquals(6, SyntheticModifiers.modifiers());
                assertNull(SyntheticModifiers.windowX());
                assertFalse(SyntheticModifiers.active());
                return null;
            });
            assertEquals(1, SyntheticModifiers.modifiers());
            assertTrue(SyntheticModifiers.active());
            assertEquals(20.0, SyntheticModifiers.windowX());
            assertEquals(30.0, SyntheticModifiers.windowY());
        }
        assertNull(SyntheticModifiers.modifiers());
        assertNull(SyntheticModifiers.windowX());
        assertFalse(SyntheticModifiers.active());
    }

    @Test
    void exceptionsCannotLeaveVirtualModifiersHeld() {
        assertThrows(IllegalStateException.class, () -> SyntheticModifiers.withModifiers(1, () -> {
            throw new IllegalStateException("dispatch failed");
        }));
        assertNull(SyntheticModifiers.modifiers());
    }
}
