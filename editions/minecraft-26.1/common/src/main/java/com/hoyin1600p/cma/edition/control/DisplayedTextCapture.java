package com.hoyin1600p.cma.edition.control;

import net.minecraft.network.chat.Component;

import java.util.Objects;

/**
 * Records chat lines and action-bar text that reach the screen without passing through ChatListener: /title actionbar
 * text, F3 debug feedback, game-event notices and mods writing to the chat directly. ChatListener dispatches are already
 * recorded from the loader's chat events, so text shown while one is running is skipped.
 */
public final class DisplayedTextCapture {
    public static final String KIND = "display";

    private static ChatFeed feed;
    private static boolean chatListenerDispatching;
    private static String lastOverlayText;

    private DisplayedTextCapture() {
    }

    public static synchronized void attach(ChatFeed chatFeed) {
        feed = Objects.requireNonNull(chatFeed, "chatFeed");
        chatListenerDispatching = false;
        lastOverlayText = null;
    }

    public static synchronized void detach() {
        feed = null;
        chatListenerDispatching = false;
        lastOverlayText = null;
    }

    public static synchronized void beginChatListenerDispatch() {
        chatListenerDispatching = true;
    }

    public static synchronized void endChatListenerDispatch() {
        chatListenerDispatching = false;
    }

    public static synchronized void recordChatLine(Component message) {
        if (feed == null || message == null || chatListenerDispatching) {
            return;
        }
        feed.record(message, KIND, false);
    }

    public static synchronized void recordOverlay(Component message) {
        if (feed == null || message == null || chatListenerDispatching) {
            return;
        }
        String text = message.getString();
        if (text.equals(lastOverlayText)) {
            return;
        }
        lastOverlayText = text;
        feed.record(message, KIND, true);
    }
}
