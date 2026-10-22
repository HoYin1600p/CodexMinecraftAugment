package com.hoyin1600p.cma.edition.control;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundChatPacket;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Fabric 1.18.2 has no receive-message events; packet and display mixins preserve the same feed. */
public final class PacketChatCapture {
    private static Consumer<Component> chat;
    private static BiConsumer<Component, Boolean> game;
    private PacketChatCapture() { }
    public static void attach(Consumer<Component> chatSink, BiConsumer<Component, Boolean> gameSink) {
        chat = chatSink; game = gameSink;
    }
    public static void record(ClientboundChatPacket packet) {
        String type = packet.getType().name();
        if (type.equals("CHAT")) { if (chat != null) chat.accept(packet.getMessage()); }
        else if (game != null) game.accept(packet.getMessage(), type.equals("GAME_INFO"));
    }
}
