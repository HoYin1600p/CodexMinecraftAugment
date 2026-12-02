package com.hoyin1600p.cma.edition.input;

import com.hoyin1600p.cma.edition.mixin.input.KeyboardInput;
import com.hoyin1600p.cma.edition.mixin.input.MouseInput;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;

import java.util.LinkedHashSet;
import java.util.Set;

/** Client-thread ownership and cleanup for handler-level raw input (Minecraft 1.21.9). */
public final class OwnedInput {
    private static final Set<InputConstants.Key> HELD = new LinkedHashSet<>();

    private OwnedInput() { }

    public static InputConstants.Key resolve(String name) {
        InputConstants.Key key;
        try { key = InputConstants.getKey(name); }
        catch (IllegalArgumentException exception) { key = InputConstants.UNKNOWN; }
        if (key.getValue() == InputConstants.UNKNOWN.getValue()
                || (key.getType() != InputConstants.Type.KEYSYM && key.getType() != InputConstants.Type.MOUSE)) {
            throw new IllegalArgumentException("Unknown raw keyboard key or mouse button: " + name);
        }
        return key;
    }

    public static void send(Minecraft minecraft, InputConstants.Key key, boolean down, int modifiers) {
        if (down) HELD.add(key); else HELD.remove(key);
        int action = down ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE;
        long window = minecraft.getWindow().handle();
        if (key.getType() == InputConstants.Type.KEYSYM) {
            int scanCode = Math.max(0, GLFW.glfwGetKeyScancode(key.getValue()));
            ((KeyboardInput) minecraft.keyboardHandler).cma$keyPress(window, action, new KeyEvent(key.getValue(), scanCode, modifiers));
        } else {
            ((MouseInput) minecraft.mouseHandler).cma$button(window, new MouseButtonInfo(key.getValue(), modifiers), action);
        }
    }

    public static boolean keyDown(long window, int key) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && window == minecraft.getWindow().handle()
                && (HELD.contains(InputConstants.Type.KEYSYM.getOrCreate(key)) || WindowInput.keyHeld(key));
    }

    public static int releaseAll() {
        int released = HELD.size();
        if (HELD.isEmpty() && !WindowInput.active()) return 0;
        Minecraft minecraft = Minecraft.getInstance();
        try {
            for (InputConstants.Key key : Set.copyOf(HELD)) send(minecraft, key, false, 0);
        } finally {
            HELD.clear();
            if (WindowInput.active()) {
                var window = WindowInput.release(minecraft);
                released += (Integer) window.get("releasedKeys") + (Integer) window.get("releasedButtons");
            }
        }
        return released;
    }
}
