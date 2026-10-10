package com.hoyin1600p.cma.edition.input;

import com.hoyin1600p.cma.edition.client.WindowCompat;
import com.hoyin1600p.cma.edition.mixin.input.KeyboardInput;
import com.hoyin1600p.cma.edition.mixin.input.MouseInput;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;

import java.util.LinkedHashSet;
import java.util.Set;

/** Client-thread ownership and cleanup for handler-level raw input. */
public final class OwnedInput {
    private static final Set<InputConstants.Key> HELD = new LinkedHashSet<>();

    private OwnedInput() { }

    public static InputConstants.Key resolve(String name) {
        InputConstants.Key key;
        try { key = InputConstants.getKey(name); }
        catch (IllegalArgumentException exception) { key = InputConstants.UNKNOWN; }
        if (key.getValue() == InputConstants.UNKNOWN.getValue()
                || (!WindowCompat.isKeyboardKey(key) && !WindowCompat.isMouseKey(key))) {
            throw new IllegalArgumentException("Unknown raw keyboard key or mouse button: " + name);
        }
        return key;
    }

    /** Modifier bits use the contract (GLFW) numbering. */
    public static void send(Minecraft minecraft, InputConstants.Key key, boolean down, int modifiers) {
        if (down) HELD.add(key); else HELD.remove(key);
        int action = down ? InputConstants.PRESS : InputConstants.RELEASE;
        long window = minecraft.getWindow().handle();
        if (WindowCompat.isKeyboardKey(key)) {
            ((KeyboardInput) minecraft.keyboardHandler).cma$keyPress(window, action, WindowCompat.keyEvent(key, modifiers));
        } else {
            ((MouseInput) minecraft.mouseHandler).cma$button(window, WindowCompat.mouseButton(key, modifiers), action);
        }
    }

    /** Whether the client's own key query (native key code) should report a key held by CMA. */
    public static boolean keyDown(long window, int nativeKey) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && window == minecraft.getWindow().handle()
                && (HELD.contains(WindowCompat.keyboardKey(nativeKey)) || WindowInput.keyHeld(WindowCompat.toContractKey(nativeKey)));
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
