package com.hoyin1600p.cma.edition.input;

import java.util.Locale;
import java.util.Set;

/** Friendly key names normalized to Minecraft InputConstants names. */
public final class RawKeyNames {
    private static final Set<String> MOUSE_BUTTONS = Set.of("left", "right", "middle");

    private RawKeyNames() { }

    public static String normalize(String requested) {
        if (requested == null || requested.isBlank()) throw new IllegalArgumentException("Raw key name is required");
        String value = requested.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("key.keyboard.") || value.startsWith("key.mouse.")) return value;
        if (value.startsWith("mouse.")) value = value.substring(6);
        if (MOUSE_BUTTONS.contains(value)) return "key.mouse." + value;
        if (value.matches("mouse[1-8]")) return "key.mouse." + value.substring(5);
        if (value.startsWith("key_")) value = value.substring(4);
        return "key.keyboard." + value.replace('_', '.');
    }

    public static String refusedReason(String key, String holdKey) {
        if ("key.keyboard.f11".equals(key) || "key.keyboard.f11".equals(holdKey)) {
            return "F11 toggles fullscreen on the owner's desktop and is not available through key.raw";
        }
        if (("key.keyboard.f3".equals(holdKey) && "key.keyboard.c".equals(key))
                || ("key.keyboard.c".equals(holdKey) && "key.keyboard.f3".equals(key))) {
            return "F3+C copies location to the clipboard and forces a debug crash when held; it is not available through key.raw";
        }
        return "";
    }
}
