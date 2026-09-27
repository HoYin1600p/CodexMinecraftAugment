package com.hoyin1600p.cma.control;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class GameplayKeyGuardTest {
    @Test void gameplayWithoutScreenIsAllowed() {
        assertEquals("",GameplayKeyGuard.blockedReason(null,false,false));
    }
    @Test void screenThatPassesEventsIsAllowed() {
        assertEquals("",GameplayKeyGuard.blockedReason("example.PassingScreen",true,false));
    }
    @Test void consumingMenuBlocksGameplayKeys() {
        String reason=GameplayKeyGuard.blockedReason("net.minecraft.client.gui.screens.PauseScreen",false,false);
        assertTrue(reason.contains("PauseScreen"));
        assertTrue(reason.contains("ui."));
    }
    @Test void overlayBlocksEvenWithoutScreen() {
        assertFalse(GameplayKeyGuard.blockedReason(null,false,true).isEmpty());
    }
}
