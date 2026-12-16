package com.hoyin1600p.cma.edition.control;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DisplayedTextCaptureTest {
    private final ChatFeed feed = new ChatFeed();

    @BeforeEach
    void attachFeed() {
        DisplayedTextCapture.attach(feed);
    }

    @AfterEach
    void detachFeed() {
        DisplayedTextCapture.detach();
    }

    @Test
    void recordsDirectChatLinesAndActionBarTextAsDisplayKind() {
        DisplayedTextCapture.recordChatLine(Component.literal("Chunk borders: shown"));
        DisplayedTextCapture.recordOverlay(Component.literal("Press Shift to dismount"));

        List<ChatFeed.ChatMessage> messages = feed.after(0L, 10).messages();
        assertEquals(2, messages.size());
        assertEquals("display", messages.get(0).kind());
        assertFalse(messages.get(0).overlay());
        assertEquals("Chunk borders: shown", messages.get(0).text());
        assertEquals("display", messages.get(1).kind());
        assertTrue(messages.get(1).overlay());
    }

    @Test
    void skipsTextShownWhileChatListenerDispatchesBecauseLoaderEventsRecordIt() {
        DisplayedTextCapture.beginChatListenerDispatch();
        DisplayedTextCapture.recordChatLine(Component.literal("server system message"));
        DisplayedTextCapture.recordOverlay(Component.literal("server action bar"));
        DisplayedTextCapture.endChatListenerDispatch();
        DisplayedTextCapture.recordChatLine(Component.literal("after dispatch"));

        List<ChatFeed.ChatMessage> messages = feed.after(0L, 10).messages();
        assertEquals(1, messages.size());
        assertEquals("after dispatch", messages.get(0).text());
    }

    @Test
    void repeatedActionBarTextIsRecordedOnceUntilItChanges() {
        DisplayedTextCapture.recordOverlay(Component.literal("Mana: 10"));
        DisplayedTextCapture.recordOverlay(Component.literal("Mana: 10"));
        DisplayedTextCapture.recordOverlay(Component.literal("Mana: 9"));
        DisplayedTextCapture.recordOverlay(Component.literal("Mana: 10"));

        List<String> texts = feed.after(0L, 10).messages().stream().map(ChatFeed.ChatMessage::text).toList();
        assertEquals(List.of("Mana: 10", "Mana: 9", "Mana: 10"), texts);
    }

    @Test
    void repeatedChatLinesAreAllRecorded() {
        DisplayedTextCapture.recordChatLine(Component.literal("Saved"));
        DisplayedTextCapture.recordChatLine(Component.literal("Saved"));

        assertEquals(2, feed.after(0L, 10).messages().size());
    }

    @Test
    void recordsNothingWithoutAnAttachedFeed() {
        DisplayedTextCapture.detach();
        DisplayedTextCapture.recordChatLine(Component.literal("lost"));
        DisplayedTextCapture.recordOverlay(Component.literal("lost"));

        assertEquals(0L, feed.latestSequence());
    }

    @Test
    void feedRetainsTheNewest1024Messages() {
        for (int index = 0; index < ChatFeed.RETAINED_MESSAGES + 10; index++) {
            DisplayedTextCapture.recordChatLine(Component.literal("line-" + index));
        }

        ChatFeed.ChatBatch batch = feed.after(0L, 100);
        assertEquals(1024, ChatFeed.RETAINED_MESSAGES);
        assertTrue(batch.truncated());
        assertEquals("line-10", batch.messages().get(0).text());
    }

    @Test
    void clearDropsEntriesWhilePreservingMonotonicSequence() {
        DisplayedTextCapture.recordChatLine(Component.literal("old-1"));
        DisplayedTextCapture.recordChatLine(Component.literal("old-2"));
        long beforeClear = feed.latestSequence();
        assertEquals(2L, beforeClear);

        feed.clear();
        assertTrue(feed.after(0L, 100).messages().isEmpty());
        assertEquals(beforeClear, feed.latestSequence());

        DisplayedTextCapture.recordChatLine(Component.literal("#cma-prefix-probe"));
        ChatFeed.ChatBatch batch = feed.after(0L, 100);
        assertEquals(1, batch.messages().size());
        assertEquals("#cma-prefix-probe", batch.messages().get(0).text());
        assertTrue(batch.messages().get(0).sequence() > beforeClear);
    }
}
