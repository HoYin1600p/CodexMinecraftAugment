package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RawKeyNamesTest {
    @Test
    void normalizesAgentFriendlyNames() {
        assertEquals("key.keyboard.f3", RawKeyNames.normalize("F3"));
        assertEquals("key.keyboard.b", RawKeyNames.normalize("b"));
        assertEquals("key.keyboard.left.shift", RawKeyNames.normalize("LEFT_SHIFT"));
        assertEquals("key.keyboard.space", RawKeyNames.normalize("KEY_SPACE"));
        assertEquals("key.keyboard.f3", RawKeyNames.normalize("key.keyboard.f3"));
        assertEquals("key.mouse.middle", RawKeyNames.normalize("middle"));
        assertEquals("key.mouse.middle", RawKeyNames.normalize("mouse.middle"));
        assertEquals("key.mouse.4", RawKeyNames.normalize("mouse4"));
        assertThrows(IllegalArgumentException.class, () -> RawKeyNames.normalize(" "));
    }

    @Test
    void refusesInputsThatActOutsideTheTest() {
        assertTrue(RawKeyNames.refusedReason("key.keyboard.f11", "").contains("F11"));
        assertTrue(RawKeyNames.refusedReason("key.keyboard.c", "key.keyboard.f3").contains("F3+C"));
        assertEquals("", RawKeyNames.refusedReason("key.keyboard.b", "key.keyboard.f3"));
        assertEquals("", RawKeyNames.refusedReason("key.keyboard.f3", ""));
        assertEquals("", RawKeyNames.refusedReason("key.mouse.middle", ""));
    }
}
