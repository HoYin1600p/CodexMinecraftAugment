package com.hoyin1600p.cma.transport;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeLogoutArmTest {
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
}
