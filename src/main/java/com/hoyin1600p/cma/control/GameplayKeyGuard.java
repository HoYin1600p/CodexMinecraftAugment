package com.hoyin1600p.cma.control;

import net.minecraft.client.Minecraft;

/**
 * Gameplay key mappings only take effect while no loading overlay covers the client and either no screen is open
 * or the screen passes events through, as vanilla {@code Minecraft.tick} handles keybinds. key.press and key.tap
 * report a failure instead of success when that is not the case; releases stay unconditional for cleanup.
 */
public final class GameplayKeyGuard {
    private GameplayKeyGuard() { }

    /** Returns why a gameplay binding would be blocked, or an empty string when it can take effect. */
    public static String blockedReason(String screenClass, boolean screenPassesEvents, boolean overlayPresent) {
        if (overlayPresent) return "A loading overlay is covering the client; gameplay key bindings are not processed";
        if (screenClass != null && !screenPassesEvents) {
            return "Screen " + screenClass + " is open and consumes keyboard input, so gameplay key bindings are blocked;"
                    + " close it first (screen.close) or use ui.* / screen key input for GUI interaction";
        }
        return "";
    }

    public static String blockedReason(Minecraft minecraft) {
        var screen = minecraft.screen;
        return blockedReason(screen == null ? null : screen.getClass().getName(),
                screen != null && screen.passEvents, minecraft.getOverlay() != null);
    }
}
