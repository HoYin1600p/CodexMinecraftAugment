package com.hoyin1600p.cma.state;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ClientStateService {
    private static final int CHAT_CAPACITY = 256;
    private static final int MAX_CHAT_RESULT = 100;

    private final Deque<ChatRecord> chat = new ArrayDeque<>(CHAT_CAPACITY);
    private long nextChatSequence = 1L;

    public synchronized void recordChat(Component message, String type, UUID sender) {
        if (message == null) {
            return;
        }
        while (chat.size() >= CHAT_CAPACITY) {
            chat.removeFirst();
        }
        chat.addLast(new ChatRecord(
                nextChatSequence++,
                Instant.now().toString(),
                type == null ? "unknown" : type,
                sender == null ? "" : sender.toString(),
                message.getString()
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

    public record ChatRecord(long sequence, String timestamp, String type, String senderUuid, String text) {
    }
}
