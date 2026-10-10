package com.hoyin1600p.cma.edition.input;

import com.hoyin1600p.cma.edition.client.WindowCompat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;

/**
 * Synthetic input delivered through the game window's own event path (the installed GLFW callbacks, or the client's
 * input handlers where the window system has no callbacks), so it reaches everything that listens there.
 * Virtual state is retained for client input polling; optional overlay mixins also supply this state to targeted
 * backends that poll the window system directly. Key codes, modifier bits and mouse buttons use the GLFW numbering in
 * every version; {@link WindowEvents} converts them to the client's native values.
 * Game thread only.
 */
public final class WindowInput {
    /** Contract modifier bits are GLFW's: Shift=1, Control=2, Alt=4, Super=8. */
    private static final int MOD_CONTROL = 2;
    private static final int MOD_ALT = 4;
    private static final Set<Integer> HELD_BUTTONS = new LinkedHashSet<>();
    private static final Set<Integer> HELD_KEYS = new LinkedHashSet<>();
    private static boolean active;
    private static double cursorX;
    private static double cursorY;

    private WindowInput() {
    }

    public static boolean active() {
        return active;
    }

    public static boolean controls(long windowHandle) {
        return active && windowHandle == Minecraft.getInstance().getWindow().handle();
    }

    public static double cursorX() {
        return cursorX;
    }

    public static double cursorY() {
        return cursorY;
    }

    /** Whether a contract mouse button (zero-based) is virtually held. */
    public static boolean buttonHeld(int button) {
        return HELD_BUTTONS.contains(button);
    }

    /** Whether a contract key (GLFW numbering) is virtually held. */
    public static boolean keyHeld(int key) {
        return HELD_KEYS.contains(key);
    }

    public static void moveTo(Minecraft minecraft, double x, double y) {
        requireWindowCoordinates(minecraft, x, y);
        double previousX = active ? cursorX : x;
        double previousY = active ? cursorY : y;
        active = true;
        cursorX = x;
        cursorY = y;
        WindowEvents.cursor(minecraft, x, y, previousX, previousY);
    }

    public static void button(Minecraft minecraft, int button, boolean press, int modifiers) {
        if (button < 0 || button > WindowEvents.MOUSE_BUTTON_LAST) {
            throw new IllegalArgumentException("Mouse button must be 0.." + WindowEvents.MOUSE_BUTTON_LAST);
        }
        requireActiveWindow();
        if (press) {
            HELD_BUTTONS.add(button);
        } else {
            HELD_BUTTONS.remove(button);
        }
        WindowEvents.button(minecraft, button, press, modifiers);
    }

    public static void scroll(Minecraft minecraft, double horizontal, double vertical) {
        requireActiveWindow();
        WindowEvents.scroll(minecraft, horizontal, vertical);
    }

    public static void key(Minecraft minecraft, int key, int scanCode, boolean press, int modifiers) {
        if (key < WindowCompat.KEY_MIN || key > WindowCompat.KEY_MAX) {
            throw new IllegalArgumentException(
                    "Key code must be a GLFW key between " + WindowCompat.KEY_MIN + " and " + WindowCompat.KEY_MAX);
        }
        active = true;
        if (press) {
            HELD_KEYS.add(key);
        } else {
            HELD_KEYS.remove(key);
        }
        WindowEvents.key(minecraft, key, scanCode, press, modifiers);
    }

    public static void typeCodePoint(Minecraft minecraft, int codePoint, int modifiers) {
        active = true;
        WindowEvents.character(minecraft, codePoint, modifiers);
    }

    static boolean deliversPlainCharacter(int modifiers) {
        return (modifiers & (MOD_CONTROL | MOD_ALT)) == 0;
    }

    /** Releases every held virtual button and key through the callbacks, then hands polling back to the OS. */
    public static Map<String, Object> release(Minecraft minecraft) {
        int buttons = HELD_BUTTONS.size();
        int keys = HELD_KEYS.size();
        boolean wasActive = active;
        if (active) {
            for (Integer button : Set.copyOf(HELD_BUTTONS)) {
                button(minecraft, button, false, 0);
            }
            for (Integer key : Set.copyOf(HELD_KEYS)) {
                key(minecraft, key, WindowCompat.scanCodeOf(key), false, 0);
            }
        }
        HELD_BUTTONS.clear();
        HELD_KEYS.clear();
        active = false;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("wasActive", wasActive);
        result.put("releasedButtons", buttons);
        result.put("releasedKeys", keys);
        return result;
    }

    /** Off the game thread no callback may run: drop the virtual state so polling returns to the OS. */
    public static Map<String, Object> abandon() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("wasActive", active);
        result.put("releasedButtons", HELD_BUTTONS.size());
        result.put("releasedKeys", HELD_KEYS.size());
        HELD_BUTTONS.clear();
        HELD_KEYS.clear();
        active = false;
        return result;
    }

    public static Map<String, Object> describe() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("active", active);
        state.put("x", cursorX);
        state.put("y", cursorY);
        state.put("heldButtons", Set.copyOf(HELD_BUTTONS));
        state.put("heldKeys", Set.copyOf(HELD_KEYS));
        return state;
    }

    /** Deliver on the client thread through installed callbacks. */
    public static void deliverSynthetic(Runnable delivery) {
        delivery.run();
    }

    private static void requireActiveWindow() {
        if (!active) {
            throw new IllegalStateException("Move the window pointer with window.pointer before pressing buttons or scrolling");
        }
    }

    private static void requireWindowCoordinates(Minecraft minecraft, double x, double y) {
        int[] size = WindowCompat.windowSize(minecraft.getWindow());
        if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0 || x >= size[0] || y >= size[1]) {
            throw new IllegalArgumentException(
                    "Window coordinates " + x + "," + y + " are outside the " + size[0] + "x" + size[1] + " game window");
        }
    }
}
