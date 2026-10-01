package com.hoyin1600p.cma.control;

import com.hoyin1600p.cma.scenario.ActionCatalog;
import com.hoyin1600p.cma.transport.BridgeActionSchemas;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WindowInputActionsTest {
    @Test
    void rejectsHoldsOutsideTheBoundedRange() {
        assertThrows(IllegalArgumentException.class, () -> WindowInputActions.click(1, 1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> WindowInputActions.click(1, 1, 0, 0, 41));
        assertNotNull(WindowInputActions.click(1, 1, 0, 0, 40));
    }

    @Test
    void rejectsUnknownButtonAndKeyActions() {
        assertThrows(IllegalArgumentException.class, () -> WindowInputActions.button(0, "hold", 0));
        assertThrows(IllegalArgumentException.class, () -> WindowInputActions.key(65, 30, "hold", 0, 2));
    }

    @Test
    void plainCharacterCallbackSkipsControlAndAltLikeGlfw() {
        assertTrue(WindowInput.deliversPlainCharacter(0));
        assertTrue(WindowInput.deliversPlainCharacter(1));
        assertFalse(WindowInput.deliversPlainCharacter(2));
        assertFalse(WindowInput.deliversPlainCharacter(4));
    }

    @Test
    void rejectsOversizedText() {
        assertThrows(IllegalArgumentException.class, () -> WindowInputActions.type("x".repeat(4097)));
    }

    @Test
    void schemasExposeEveryWindowActionAsMutating() {
        BridgeActionSchemas schemas = new BridgeActionSchemas(new ActionCatalog());
        for (String name : List.of("window.pointer", "window.button", "window.click", "window.scroll", "window.key", "window.type", "window.release")) {
            assertNotNull(schemas.get(name), name);
            assertFalse(schemas.readOnlyActions().contains(name), name);
        }
        assertEquals(List.of("tap", "press", "release"), schemas.get("window.key").arguments().stream()
                .filter(argument -> argument.name().equals("action")).findFirst().orElseThrow().enumValues());
    }

    @Test
    void windowCallbacksRunAsSyntheticInputSoIsolationMixinsLetThemThrough() {
        boolean[] dispatching = new boolean[1];
        WindowInput.deliverSynthetic(() -> dispatching[0] = BackgroundInput.dispatchingSynthetic());
        assertTrue(dispatching[0]);
        assertFalse(BackgroundInput.dispatchingSynthetic());
    }
}
