package com.hoyin1600p.cma.control;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PrivateClipboardTest {
    @AfterEach
    void endOwnership() { PrivateClipboard.endAgentOwnership(); }

    @Test
    void setSwitchesTheGameToThePrivateClipboardWithoutALease() throws Exception {
        assertFalse(PrivateClipboard.active());
        PrivateClipboard.set("VH1:eyJuIjoiSW1wbG9kZSJ9").start(null);
        assertTrue(PrivateClipboard.active());
        assertEquals("VH1:eyJuIjoiSW1wbG9kZSJ9", PrivateClipboard.text());
    }

    @Test
    void gameCopiesLandInThePrivateClipboard() throws Exception {
        PrivateClipboard.set("probe").start(null);
        PrivateClipboard.storeFromGame("VH1:copied");
        assertEquals("VH1:copied", PrivateClipboard.text());
    }

    @Test
    void disarmEndsAndClearsThePrivateClipboard() throws Exception {
        PrivateClipboard.set("probe").start(null);
        PrivateClipboard.endAgentOwnership();
        assertFalse(PrivateClipboard.active());
        assertEquals("", PrivateClipboard.text());
    }
}
