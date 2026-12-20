package com.hoyin1600p.cma.edition.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PauseOnLostFocusPolicyTest {
    private static final Path CLIENT_CORE = Path.of("common", "src", "main", "java", "com", "hoyin1600p", "cma", "edition", "CmaClientCore.java");

    @Test
    void switchesAnEnabledSettingOffAndSavesItOnce() {
        RecordingSetting setting = new RecordingSetting(true);
        assertTrue(PauseOnLostFocusPolicy.enforce(setting));
        assertFalse(setting.enabled);
        assertEquals(1, setting.saves);
        assertFalse(PauseOnLostFocusPolicy.enforce(setting));
        assertEquals(1, setting.saves);
    }

    @Test
    void leavesADisabledSettingAndOptionsFileAlone() {
        RecordingSetting setting = new RecordingSetting(false);
        assertFalse(PauseOnLostFocusPolicy.enforce(setting));
        assertEquals(0, setting.saves);
    }

    @Test
    void everyClientTickEnforcesThePolicy() throws IOException {
        String source = Files.readString(findClientCore()).replace("\r\n", "\n");
        int tickStart = source.indexOf("public void onClientTick(Minecraft minecraft)");
        int tickEnd = source.indexOf("\n    }\n", tickStart);
        assertTrue(tickStart >= 0 && source.substring(tickStart, tickEnd).contains("PauseOnLostFocusPolicy.enforce("),
            "CmaClientCore.onClientTick must keep Pause on Lost Focus off");
    }

    private static Path findClientCore() {
        for (Path directory = Path.of("").toAbsolutePath(); directory != null; directory = directory.getParent()) {
            Path candidate = directory.resolve("editions/minecraft-26.1").resolve(CLIENT_CORE);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Cannot find " + CLIENT_CORE + " above " + Path.of("").toAbsolutePath());
    }

    private static final class RecordingSetting implements PauseOnLostFocusPolicy.Setting {
        private boolean enabled;
        private int saves;

        private RecordingSetting(boolean enabled) {
            this.enabled = enabled;
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public void disable() {
            enabled = false;
        }

        @Override
        public void save() {
            saves++;
        }
    }
}
