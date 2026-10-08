package com.hoyin1600p.cma.control;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PauseOnLostFocusPolicyTest {
    @Test void switchesAnEnabledSettingOffAndSavesItOnce() {
        RecordingSetting setting = new RecordingSetting(true);
        assertTrue(PauseOnLostFocusPolicy.enforce(setting));
        assertFalse(setting.enabled);
        assertEquals(1, setting.saves);
        assertFalse(PauseOnLostFocusPolicy.enforce(setting));
        assertEquals(1, setting.saves);
    }

    @Test void leavesADisabledSettingAndOptionsFileAlone() {
        RecordingSetting setting = new RecordingSetting(false);
        assertFalse(PauseOnLostFocusPolicy.enforce(setting));
        assertEquals(0, setting.saves);
    }

    @Test void everyClientTickEnforcesThePolicy() throws IOException {
        String source = Files.readString(Path.of("src/main/java/com/hoyin1600p/cma/CodexMinecraftAugment.java"));
        int tickStart = source.indexOf("public void onClientTick(");
        int tickEnd = source.indexOf("\n    }\n", tickStart);
        assertTrue(tickStart >= 0 && source.substring(tickStart, tickEnd).contains("ClientFocus.tick("),
                "CodexMinecraftAugment.onClientTick must keep Pause on Lost Focus off");
    }

    private static final class RecordingSetting implements PauseOnLostFocusPolicy.Setting {
        private boolean enabled;
        private int saves;

        private RecordingSetting(boolean enabled) { this.enabled = enabled; }

        @Override public boolean enabled() { return enabled; }

        @Override public void disable() { enabled = false; }

        @Override public void save() { saves++; }
    }
}
