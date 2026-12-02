package com.hoyin1600p.cma.edition.observation;

import net.minecraft.network.chat.Component;

/** Reads a widget's message; mod widgets may leave it null (Tom's Simple Storage terminal). */
public final class WidgetLabels {
    private WidgetLabels() {
    }

    public static String text(Component message) {
        return message == null ? "" : message.getString();
    }
}
