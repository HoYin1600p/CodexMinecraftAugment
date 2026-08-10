package com.hoyin1600p.cma.state;

import net.minecraft.network.chat.TextComponent;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientStateServiceTest {
    @Test
    void returnsChatIncrementallyBySequence() {
        ClientStateService service = new ClientStateService();
        service.recordChat(new TextComponent("first"), "CHAT", UUID.randomUUID());
        service.recordChat(new TextComponent("second"), "SYSTEM", null);

        ClientStateService.ChatBatch first = service.chatAfter(0, 1);
        assertEquals(1, first.messages().size());
        assertEquals("first", first.messages().get(0).text());
        assertEquals(1L, first.nextSequence());
        assertFalse(first.truncated());

        ClientStateService.ChatBatch second = service.chatAfter(first.nextSequence(), 10);
        assertEquals(1, second.messages().size());
        assertEquals("second", second.messages().get(0).text());
        assertEquals(2L, second.latestSequence());
    }

    @Test
    void boundsRetentionAndReportsAStaleCursor() {
        ClientStateService service = new ClientStateService();
        for (int index = 0; index < 300; index++) {
            service.recordChat(new TextComponent("message-" + index), "CHAT", null);
        }

        ClientStateService.ChatBatch batch = service.chatAfter(1, 1000);
        assertTrue(batch.truncated());
        assertEquals(100, batch.messages().size());
        assertTrue(batch.oldestSequence() > 1L);
    }

    @Test
    void clearsChatAtTheSessionBoundary() {
        ClientStateService service = new ClientStateService();
        service.recordChat(new TextComponent("old server"), "CHAT", null);
        service.clearChat();

        ClientStateService.ChatBatch batch = service.chatAfter(0, 10);
        assertTrue(batch.messages().isEmpty());
        assertEquals(0L, batch.latestSequence());
    }
}
