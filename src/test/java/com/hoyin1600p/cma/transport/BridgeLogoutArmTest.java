package com.hoyin1600p.cma.transport;

import com.hoyin1600p.cma.control.PrivateClipboard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeLogoutArmTest {
    @AfterEach
    void cleanupClipboard() {
        PrivateClipboard.endAgentOwnership();
    }
    @Test
    void singleplayerLogoutKeepsAnExplicitAutoArm() {
        assertTrue(BridgeService.preservesArmAfterLogout(false, true, false, true));
    }

    @Test
    void multiplayerLogoutKeepsTheArmOnlyWhenMultiplayerControlIsAlsoAllowed() {
        assertTrue(BridgeService.preservesArmAfterLogout(true, true, true, true));
        assertFalse(BridgeService.preservesArmAfterLogout(true, true, false, true));
    }

    @Test
    void logoutDisarmsWithoutAutoArmOrWhenTheBridgeIsStopped() {
        assertFalse(BridgeService.preservesArmAfterLogout(false, false, true, true));
        assertFalse(BridgeService.preservesArmAfterLogout(true, false, true, true));
        assertFalse(BridgeService.preservesArmAfterLogout(false, true, true, false));
    }

    @Test
    void stopEndsPrivateClipboardOwnership() throws Exception {
        PrivateClipboard.set("VH1:probe").start(null);
        assertTrue(PrivateClipboard.active());

        new BridgeService().stop();

        assertFalse(PrivateClipboard.active());
        assertEquals("", PrivateClipboard.text());
    }
}
