package com.hoyin1600p.cma.state;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TranslatableComponent;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ClientStateService {
    private static final int CHAT_CAPACITY = 1024;
    private static final int MAX_CHAT_RESULT = 100;
    private static final int RECENT_EVENT_MESSAGES = 16;

    private final Deque<ChatRecord> chat = new ArrayDeque<>(CHAT_CAPACITY);
    /** Network messages already recorded from ClientChatReceivedEvent, by identity, so their display is not recorded twice. */
    private final Deque<Component> recentEventMessages = new ArrayDeque<>(RECENT_EVENT_MESSAGES);
    private long nextChatSequence = 1L;

    public synchronized void recordChat(Component message, String type, UUID sender) {
        if (message == null) {
            return;
        }
        if (recentEventMessages.size() >= RECENT_EVENT_MESSAGES) {
            recentEventMessages.removeFirst();
        }
        recentEventMessages.addLast(message);
        append(message, type, sender);
    }

    /**
     * Text shown without a network chat event: client-side command output and mod messages added straight to the chat
     * (type CLIENT), and action-bar overlay text (type ACTION_BAR). Neither counts as server acknowledgement.
     */
    public synchronized void recordDisplayed(Component message, String type) {
        if (message == null) {
            return;
        }
        for (java.util.Iterator<Component> iterator = recentEventMessages.iterator(); iterator.hasNext(); ) {
            if (iterator.next() == message) {
                iterator.remove();
                return;
            }
        }
        append(message, type, null);
    }

    private void append(Component message, String type, UUID sender) {
        while (chat.size() >= CHAT_CAPACITY) {
            chat.removeFirst();
        }
        chat.addLast(new ChatRecord(
                nextChatSequence++,
                Instant.now().toString(),
                type == null ? "unknown" : type,
                sender == null ? "" : sender.toString(),
                message.getString(),
                Component.Serializer.toJson(message),
                message instanceof TranslatableComponent translatable ? translatable.getKey() : "",
                message.getStyle().getColor() == null ? "" : message.getStyle().getColor().toString()
        ));
    }

    public synchronized ChatBatch chatAfter(long afterSequence, int requestedLimit) {
        int limit = Math.max(1, Math.min(MAX_CHAT_RESULT, requestedLimit));
        long latestSequence = nextChatSequence - 1L;
        long oldestSequence = chat.isEmpty() ? nextChatSequence : chat.getFirst().sequence();
        boolean truncated = afterSequence > 0L && afterSequence < oldestSequence - 1L;
        List<ChatRecord> records = new ArrayList<>(Math.min(limit, chat.size()));
        for (ChatRecord record : chat) {
            if (record.sequence() > afterSequence) {
                records.add(record);
                if (records.size() >= limit) {
                    break;
                }
            }
        }
        long nextSequence = records.isEmpty()
                ? Math.max(afterSequence, latestSequence)
                : records.get(records.size() - 1).sequence();
        return new ChatBatch(oldestSequence, latestSequence, nextSequence, truncated, List.copyOf(records));
    }

    public synchronized void clearChat() {
        chat.clear();
        nextChatSequence = 1L;
    }

    public synchronized long latestChatSequence() {
        return nextChatSequence - 1L;
    }

    public static boolean isCommandRejection(ChatRecord record) {
        if (record == null || !record.systemMessage()) {
            return false;
        }
        String key = record.translationKey().toLowerCase(java.util.Locale.ROOT);
        // Only the top-level style counts: the /data get NBT pretty-printer colours nested parts red.
        boolean red = "red".equalsIgnoreCase(record.color());
        if (isErrorTranslationKey(key)) {
            return true;
        }
        if (key.startsWith("commands.") || key.startsWith("command.")) {
            // Vanilla success feedback (commands.data.entity.query, commands.time.set, ...). Its arguments can hold
            // arbitrary text, so the text heuristics below must not run on it.
            return red;
        }
        String text = record.text().toLowerCase(java.util.Locale.ROOT);
        boolean knownText = text.contains("unknown or incomplete command")
                || text.contains("unknown command")
                || text.contains("incorrect argument")
                || text.contains("you do not have permission")
                || text.contains("no player was found")
                || text.contains("no entity was found")
                || text.contains("expected whitespace")
                || text.contains("expected argument")
                || text.contains("at position");
        return knownText || red;
    }

    /** Translation keys vanilla uses for command errors (parse, context, permission, argument and generic failures). */
    static boolean isErrorTranslationKey(String lowerCaseKey) {
        return lowerCaseKey.startsWith("command.unknown")
                || lowerCaseKey.startsWith("command.context")
                || lowerCaseKey.startsWith("command.exception")
                || lowerCaseKey.startsWith("commands.generic.exception")
                || lowerCaseKey.startsWith("commands.generic.permission")
                || lowerCaseKey.startsWith("commands.generic.unsupported")
                || lowerCaseKey.startsWith("commands.generic.notfound")
                || lowerCaseKey.startsWith("argument.");
    }

    public List<Map<String, Object>> onlinePlayers(Minecraft minecraft) {
        if (minecraft == null || minecraft.getConnection() == null) {
            return List.of();
        }
        UUID localPlayerId = minecraft.player == null ? null : minecraft.player.getUUID();
        List<Map<String, Object>> players = new ArrayList<>();
        for (PlayerInfo info : minecraft.getConnection().getOnlinePlayers()) {
            Map<String, Object> player = new LinkedHashMap<>();
            player.put("uuid", info.getProfile().getId().toString());
            player.put("name", info.getProfile().getName());
            player.put("displayName", info.getTabListDisplayName() == null
                    ? info.getProfile().getName()
                    : info.getTabListDisplayName().getString());
            player.put("gameMode", info.getGameMode() == null ? "unknown" : info.getGameMode().getName());
            player.put("latencyMs", info.getLatency());
            player.put("local", info.getProfile().getId().equals(localPlayerId));
            players.add(Map.copyOf(player));
        }
        return List.copyOf(players);
    }

    public record ChatBatch(
            long oldestSequence,
            long latestSequence,
            long nextSequence,
            boolean truncated,
            List<ChatRecord> messages
    ) {
    }

    public record ChatRecord(
            long sequence,
            String timestamp,
            String type,
            String senderUuid,
            String text,
            String json,
            String translationKey,
            String color
    ) {
        public boolean systemMessage() {
            return "SYSTEM".equalsIgnoreCase(type) || "GAME_INFO".equalsIgnoreCase(type);
        }
    }
}
