package com.hoyin1600p.cma.edition.input;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RawKeyNamesTest {
    @Test void normalizesKeyboardAndMouseNames() {
        assertEquals("key.keyboard.f3", RawKeyNames.normalize(" F3 "));
        assertEquals("key.keyboard.left.shift", RawKeyNames.normalize("LEFT_SHIFT"));
        assertEquals("key.mouse.middle", RawKeyNames.normalize("mouse.middle"));
        assertEquals("key.mouse.4", RawKeyNames.normalize("mouse4"));
        assertEquals("key.keyboard.space", RawKeyNames.normalize("key.keyboard.space"));
    }

    @Test void refusesDesktopAndCrashInputsInEitherOrder() {
        assertFalse(RawKeyNames.refusedReason("key.keyboard.f11", "").isEmpty());
        assertFalse(RawKeyNames.refusedReason("key.keyboard.c", "key.keyboard.f3").isEmpty());
        assertFalse(RawKeyNames.refusedReason("key.keyboard.f3", "key.keyboard.c").isEmpty());
        assertEquals("", RawKeyNames.refusedReason("key.keyboard.b", "key.keyboard.f3"));
        assertThrows(IllegalArgumentException.class, () -> RawKeyNames.normalize(" "));
    }
}
