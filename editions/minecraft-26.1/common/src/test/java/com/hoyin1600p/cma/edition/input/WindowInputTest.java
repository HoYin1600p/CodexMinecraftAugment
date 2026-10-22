package com.hoyin1600p.cma.edition.input;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WindowInputTest {
    @Test void plainCharactersFollowGlfwModifierRules() {
        assertTrue(WindowInput.deliversPlainCharacter(0));
        assertTrue(WindowInput.deliversPlainCharacter(1));
        assertFalse(WindowInput.deliversPlainCharacter(2));
        assertFalse(WindowInput.deliversPlainCharacter(4));
        assertFalse(WindowInput.deliversPlainCharacter(6));
    }
}
