package com.hoyin1600p.cma.edition.input;

import com.hoyin1600p.cma.edition.client.WindowCompat;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;

/**
 * Delivers synthetic window input to the client's input handlers (Minecraft 26.3). SDL has no per-window callbacks to
 * wrap: the SDL event loop calls these handlers itself, so the same calls are made here. Arguments use the contract
 * numbering (GLFW key codes, GLFW modifier bits, zero-based mouse buttons) and are converted. Selected by the build.
 */
public final class WindowEvents {
    public static final int MOUSE_BUTTON_LAST = 7;

    private WindowEvents() {
    }

    public static void cursor(Minecraft minecraft, double x, double y, double previousX, double previousY) {
        long window = minecraft.getWindow().handle();
        WindowInput.deliverSynthetic(() -> minecraft.mouseHandler.onMove(window, x, y, x - previousX, y - previousY));
    }

    public static void button(Minecraft minecraft, int button, boolean press, int modifiers) {
        long window = minecraft.getWindow().handle();
        int action = press ? InputConstants.PRESS : InputConstants.RELEASE;
        WindowInput.deliverSynthetic(() -> minecraft.mouseHandler.onButton(window, WindowCompat.mouseButton(button, modifiers), action));
    }

    public static void scroll(Minecraft minecraft, double horizontal, double vertical) {
        long window = minecraft.getWindow().handle();
        WindowInput.deliverSynthetic(() -> minecraft.mouseHandler.onScroll(window, horizontal, vertical));
    }

    public static void key(Minecraft minecraft, int key, int scanCode, boolean press, int modifiers) {
        long window = minecraft.getWindow().handle();
        int action = press ? InputConstants.PRESS : InputConstants.RELEASE;
        WindowInput.deliverSynthetic(() -> minecraft.keyboardHandler.keyPress(window, action, WindowCompat.keyEvent(key, scanCode, modifiers)));
    }

    /** Like SDL's text input event: delivered only for unmodified characters, which is when SDL produces text. */
    public static void character(Minecraft minecraft, int codePoint, int modifiers) {
        if (!WindowInput.deliversPlainCharacter(modifiers)) {
            return;
        }
        long window = minecraft.getWindow().handle();
        String text = new String(Character.toChars(codePoint));
        WindowInput.deliverSynthetic(() -> minecraft.keyboardHandler.textInput(window, text));
    }
}
