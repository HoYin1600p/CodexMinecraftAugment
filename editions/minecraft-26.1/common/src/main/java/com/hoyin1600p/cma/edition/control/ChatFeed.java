package com.hoyin1600p.cma.edition.control;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Retains the newest chat, system, action-bar and directly displayed messages behind a monotonically increasing cursor. */
public final class ChatFeed {
    public static final int RETAINED_MESSAGES = 1024;
    private static final TextColor ERROR_COLOR = TextColor.fromLegacyFormat(ChatFormatting.RED);

    private final Deque<ChatMessage> messages = new ArrayDeque<>();
    private long nextSequence = 1L;

    public synchronized void record(Component message, String kind, boolean overlay) {
        messages.addLast(new ChatMessage(
                nextSequence++,
                Instant.now().toString(),
                kind,
                overlay,
                isError(message),
                message.getString()
        ));
        while (messages.size() > RETAINED_MESSAGES) {
            messages.removeFirst();
        }
    }

    public synchronized void clear() {
        messages.clear();
    }

    public synchronized long latestSequence() {
        return nextSequence - 1L;
    }

    public synchronized ChatBatch after(long sequence, int limit) {
        long oldest = messages.isEmpty() ? nextSequence : messages.getFirst().sequence();
        List<ChatMessage> result = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message.sequence() > sequence) {
                result.add(message);
                if (result.size() >= limit) {
                    break;
                }
            }
        }
        return new ChatBatch(result, nextSequence - 1L, sequence < oldest - 1L);
    }

    private static boolean isError(Component message) {
        if (ERROR_COLOR.equals(message.getStyle().getColor())) {
            return true;
        }
        for (Component sibling : message.getSiblings()) {
            if (sibling.getString().isBlank()) {
                continue;
            }
            return ERROR_COLOR.equals(sibling.getStyle().getColor());
        }
        return false;
    }

    public record ChatMessage(long sequence, String receivedAt, String kind, boolean overlay, boolean error, String text) {
    }

    public record ChatBatch(List<ChatMessage> messages, long nextSequence, boolean truncated) {
    }
}
