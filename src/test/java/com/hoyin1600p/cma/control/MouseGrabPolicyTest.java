package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MouseGrabPolicyTest {
    @AfterEach
    void cleanup() {
        MouseGrabPolicy.resetForTests();
        System.clearProperty(MouseGrabPolicy.SYSTEM_PROPERTY);
    }

    @Test
    void allowsNormalGrabWhenUnarmedAndNotConfigured() {
        assertFalse(MouseGrabPolicy.shouldSuppress(false, false, true, false, null));
        assertFalse(MouseGrabPolicy.shouldSuppress(false, false, false, false, null));
    }

    @Test
    void suppressesAlwaysWhenConfiguredOrIsolated() {
        assertTrue(MouseGrabPolicy.shouldSuppress(true, false, true, false, null));
        assertTrue(MouseGrabPolicy.shouldSuppress(true, true, true, false, null));
        assertTrue(MouseGrabPolicy.shouldSuppress(false, false, true, true, null));
    }

    @Test
    void suppressesWhenArmedAndWindowUnfocusedButAllowsFocusedHumanPlay() {
        assertTrue(MouseGrabPolicy.shouldSuppress(false, true, false, false, null));
        assertFalse(MouseGrabPolicy.shouldSuppress(false, true, true, false, null));
    }

    @Test
    void systemPropertyOverridesConfigAndFocusState() {
        assertTrue(MouseGrabPolicy.shouldSuppress(false, false, true, false, "true"));
        assertFalse(MouseGrabPolicy.shouldSuppress(true, true, false, true, "false"));
        // Invalid values fall back to normal evaluation
        assertTrue(MouseGrabPolicy.shouldSuppress(true, false, true, false, "maybe"));
    }

    @Test
    void liveAccessorsReflectConfiguredAndArmedState() {
        MouseGrabPolicy.configure(true);
        MouseGrabPolicy.setBridgeArmed(true);
        assertTrue(MouseGrabPolicy.configuredSuppress());
        assertTrue(MouseGrabPolicy.bridgeArmed());
        assertTrue(MouseGrabPolicy.shouldSuppress(true, false));

        System.setProperty(MouseGrabPolicy.SYSTEM_PROPERTY, "false");
        assertFalse(MouseGrabPolicy.shouldSuppress(false, true));
    }
}
