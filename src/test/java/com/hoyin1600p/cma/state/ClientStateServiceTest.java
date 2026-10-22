package com.hoyin1600p.cma.state;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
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
        for (int index = 0; index < 1100; index++) {
            service.recordChat(new TextComponent("message-" + index), "CHAT", null);
        }

        ClientStateService.ChatBatch batch = service.chatAfter(1, 1000);
        assertTrue(batch.truncated());
        assertEquals(100, batch.messages().size());
        assertTrue(batch.oldestSequence() > 1L);
    }

    @Test
    void recordsClientAndActionBarTextOnceWithoutCountingAsServerFeedback() {
        ClientStateService service = new ClientStateService();
        TextComponent network = new TextComponent("from server");
        service.recordChat(network, "SYSTEM", null);
        service.recordDisplayed(network, "CLIENT");
        service.recordDisplayed(new TextComponent("Chunk sorting: on"), "CLIENT");
        service.recordDisplayed(new TextComponent("Gem socketed"), "ACTION_BAR");

        ClientStateService.ChatBatch batch = service.chatAfter(0, 10);
        assertEquals(3, batch.messages().size());
        assertEquals("CLIENT", batch.messages().get(1).type());
        assertEquals("Chunk sorting: on", batch.messages().get(1).text());
        assertEquals("ACTION_BAR", batch.messages().get(2).type());
        assertFalse(batch.messages().get(1).systemMessage());
        assertFalse(batch.messages().get(2).systemMessage());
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

    @Test
    void classifiesRedSystemCommandErrorsButNotNormalFeedback() {
        ClientStateService service = new ClientStateService();
        service.recordChat(
                new TextComponent("Unknown or incomplete command").withStyle(ChatFormatting.RED),
                "SYSTEM",
                null
        );
        service.recordChat(new TextComponent("Set the time to 1000"), "SYSTEM", null);

        ClientStateService.ChatBatch batch = service.chatAfter(0, 10);
        assertTrue(ClientStateService.isCommandRejection(batch.messages().get(0)));
        assertFalse(ClientStateService.isCommandRejection(batch.messages().get(1)));
        assertTrue(batch.messages().get(0).json().contains("red"));
    }

    @Test
    void dataGetNbtOutputWithRedNestedPartsIsNotARejection() {
        ClientStateService service = new ClientStateService();
        TextComponent nbt = new TextComponent("{Health: 20.0");
        nbt.append(new TextComponent("f").withStyle(ChatFormatting.RED));
        nbt.append(new TextComponent(", Air: 300").withStyle(ChatFormatting.GOLD));
        nbt.append(new TextComponent("s").withStyle(ChatFormatting.RED));
        nbt.append(new TextComponent("}"));
        service.recordChat(new TranslatableComponent("commands.data.entity.query", "Dev", nbt), "SYSTEM", null);

        ClientStateService.ChatRecord record = service.chatAfter(0, 10).messages().get(0);
        assertTrue(record.json().contains("red"));
        assertFalse(ClientStateService.isCommandRejection(record));
    }

    @Test
    void successFeedbackWithErrorLookingTextIsNotARejection() {
        ClientStateService service = new ClientStateService();
        service.recordChat(new TranslatableComponent("commands.data.entity.query", "Dev",
                new TextComponent("{CustomName: \"unknown command at position 3\"}")), "SYSTEM", null);
        assertFalse(ClientStateService.isCommandRejection(service.chatAfter(0, 10).messages().get(0)));
    }

    @Test
    void errorTranslationKeysAreRejectedEvenWithoutColour() {
        ClientStateService service = new ClientStateService();
        service.recordChat(new TranslatableComponent("command.unknown.command"), "SYSTEM", null);
        service.recordChat(new TranslatableComponent("command.context.here"), "SYSTEM", null);
        service.recordChat(new TranslatableComponent("commands.generic.permission"), "SYSTEM", null);
        service.recordChat(new TranslatableComponent("argument.entity.notfound.player"), "SYSTEM", null);
        for (ClientStateService.ChatRecord record : service.chatAfter(0, 10).messages()) {
            assertTrue(ClientStateService.isCommandRejection(record), record.translationKey());
        }
    }

    @Test
    void redTopLevelPermissionTextIsStillRejected() {
        ClientStateService service = new ClientStateService();
        service.recordChat(new TextComponent("You do not have permission to use this command"), "SYSTEM", null);
        service.recordChat(new TextComponent("Some failure").withStyle(ChatFormatting.RED), "SYSTEM", null);
        for (ClientStateService.ChatRecord record : service.chatAfter(0, 10).messages()) {
            assertTrue(ClientStateService.isCommandRejection(record));
        }
    }

    @Test
    void unacknowledgedHintExplainsSilentNoOps() {
        assertTrue(com.hoyin1600p.cma.control.CommandDispatch.UNACKNOWLEDGED_HINT.contains("allowUnverified"));
    }
}
