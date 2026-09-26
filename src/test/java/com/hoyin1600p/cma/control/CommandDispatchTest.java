package com.hoyin1600p.cma.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandDispatchTest {
    @Test
    void normalizesLeadingSlashAndWhitespace() {
        assertEquals("/time set day", CommandDispatch.normalize("  time set day "));
        assertEquals("/time set day", CommandDispatch.normalize("/time set day"));
    }

    @Test
    void rejectsBlankCommands() {
        assertThrows(IllegalArgumentException.class, () -> CommandDispatch.normalize(" "));
        assertThrows(IllegalArgumentException.class, () -> CommandDispatch.normalize(null));
    }

    @Test
    void acceptsCommandAtChatLimit() {
        String command = "/" + "a".repeat(CommandDispatch.MAX_CHAT_LENGTH - 1);
        assertEquals(command, CommandDispatch.normalize(command));
    }

    @Test
    void rejectsCommandsMinecraftWouldTruncate() {
        String command = "setblock 0 0 0 minecraft:chest" + "x".repeat(CommandDispatch.MAX_CHAT_LENGTH);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> CommandDispatch.normalize(command));
        assertTrue(error.getMessage().contains("truncates"));
    }
}
