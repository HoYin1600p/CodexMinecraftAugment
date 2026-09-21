package com.hoyin1600p.cma.control;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SyntheticScreenModifiersTest {
    @AfterEach void cleanup() { RenderHoverLease.clear(); }

    @Test void shiftIsVisibleToBothHelpersAndDirectPollingWithoutBackgroundLease() {
        assertNull(SyntheticScreenModifiers.keyDownOverride(340));
        SyntheticScreenModifiers.withModifiers(1, () -> {
            assertTrue(SyntheticScreenModifiers.shiftDown());
            assertEquals(Boolean.TRUE, SyntheticScreenModifiers.keyDownOverride(340));
            assertEquals(Boolean.TRUE, SyntheticScreenModifiers.keyDownOverride(344));
            assertEquals(Boolean.FALSE, SyntheticScreenModifiers.keyDownOverride(341));
            assertNull(SyntheticScreenModifiers.keyDownOverride(32)); // AE2 space shortcut remains native.
            return null;
        });
        assertNull(SyntheticScreenModifiers.keyDownOverride(340));
        assertFalse(SyntheticScreenModifiers.overridesModifiers());
    }
    @Test void explicitZeroAndNestedExceptionRestoreCorrectScope() {
        SyntheticScreenModifiers.withModifiers(0, () -> {
            assertEquals(Boolean.FALSE, SyntheticScreenModifiers.keyDownOverride(340));
            assertThrows(IllegalStateException.class, () -> SyntheticScreenModifiers.withModifiers(3, () -> {
                assertEquals(Boolean.TRUE, SyntheticScreenModifiers.keyDownOverride(345));
                throw new IllegalStateException("test");
            }));
            assertTrue(SyntheticScreenModifiers.overridesModifiers());
            assertEquals(Boolean.FALSE, SyntheticScreenModifiers.keyDownOverride(340));
            return null;
        });
        assertFalse(SyntheticScreenModifiers.overridesModifiers());
    }
    @Test void allModifierPairsAndNonModifiersRemainDistinct() {
        SyntheticScreenModifiers.withModifiers(15, () -> {
            for (int key = 340; key <= 347; key++) assertEquals(Boolean.TRUE, SyntheticScreenModifiers.keyDownOverride(key));
            assertNull(SyntheticScreenModifiers.keyDownOverride(65));
            return null;
        });
    }
    @Test void renderOverrideIsBoundedAndDoesNotLeakToOtherThreads() throws Exception {
        try (var lease = RenderHoverLease.acquire(1, 1, 2, () -> true)) {
            assertEquals(Boolean.TRUE, SyntheticScreenModifiers.keyDownOverride(340));
            AtomicReference<Boolean> other = new AtomicReference<>();
            Thread thread = new Thread(() -> other.set(SyntheticScreenModifiers.keyDownOverride(340)));
            thread.start(); thread.join();
            assertNull(other.get());
        }
        assertNull(SyntheticScreenModifiers.keyDownOverride(340));
    }
}
