package com.hoyin1600p.cma.edition.control;

import net.minecraft.network.chat.Component;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Fabric 1.19.2 lacks ClientReceiveMessageEvents; ChatListener hooks forward to ChatFeed when attached. */
public final class PacketChatCapture {
    private static Consumer<Component> chat;
    private static BiConsumer<Component, Boolean> game;

    private PacketChatCapture() {
    }

    public static void attach(Consumer<Component> chatSink, BiConsumer<Component, Boolean> gameSink) {
        chat = chatSink;
        game = gameSink;
    }

    public static void recordChat(Component decorated) {
        if (chat != null && decorated != null) {
            chat.accept(decorated);
        }
    }

    public static void recordGame(Component message, boolean overlay) {
        if (game != null && message != null) {
            game.accept(message, overlay);
        }
    }
}