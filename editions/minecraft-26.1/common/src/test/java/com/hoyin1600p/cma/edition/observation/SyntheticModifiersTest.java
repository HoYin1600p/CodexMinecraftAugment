package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SuppressWarnings("try") // scopes are held only for their close()
class SyntheticModifiersTest {
    @Test
    void restoresHoverAfterNestedClickAndReleasesOnClose() {
        assertNull(SyntheticModifiers.modifiers());
        try (var ignored = SyntheticModifiers.hover(1, 20, 30)) {
            assertEquals(1, SyntheticModifiers.modifiers());
            SyntheticModifiers.withModifiers(6, () -> {
                assertEquals(6, SyntheticModifiers.modifiers());
                assertNull(SyntheticModifiers.windowX());
                return null;
            });
            assertEquals(1, SyntheticModifiers.modifiers());
            assertEquals(20.0, SyntheticModifiers.windowX());
            assertEquals(30.0, SyntheticModifiers.windowY());
        }
        assertNull(SyntheticModifiers.modifiers());
        assertNull(SyntheticModifiers.windowX());
    }

    @Test
    void exceptionsCannotLeaveVirtualModifiersHeld() {
        assertThrows(IllegalStateException.class, () -> SyntheticModifiers.withModifiers(1, () -> {
            throw new IllegalStateException("dispatch failed");
        }));
        assertNull(SyntheticModifiers.modifiers());
    }
}
