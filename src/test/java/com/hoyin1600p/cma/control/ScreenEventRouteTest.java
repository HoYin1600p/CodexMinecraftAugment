package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ScreenEventRouteTest {
    @Test void consumedOverlayInputDoesNotReachScreen() {
        assertTrue(ScreenEventRoute.dispatch(() -> true,
                () -> { fail("screen must not receive consumed overlay input"); return false; },
                () -> { fail("post must not receive consumed overlay input"); return false; }));
    }
    @Test void unhandledScreenInputReachesPostInOrder() {
        List<String> order = new ArrayList<>();
        assertTrue(ScreenEventRoute.dispatch(() -> { order.add("pre"); return false; },
                () -> { order.add("screen"); return false; },
                () -> { order.add("post"); return true; }));
        assertEquals(List.of("pre", "screen", "post"), order);
    }
    @Test void mousePostCanOverrideHandledScreenUnlikeKeyboardPost() {
        assertFalse(ScreenEventRoute.mouse(() -> false, () -> true, handled -> {
            assertTrue(handled); return false;
        }));
        assertTrue(ScreenEventRoute.dispatch(() -> false, () -> true,
                () -> { fail("keyboard post must be skipped when screen handles input"); return false; }));
    }
}
