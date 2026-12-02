package com.hoyin1600p.cma.edition.input;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWCharCallback;
import org.lwjgl.glfw.GLFWCharModsCallback;
import org.lwjgl.glfw.GLFWCursorPosCallback;
import org.lwjgl.glfw.GLFWKeyCallback;
import org.lwjgl.glfw.GLFWMouseButtonCallback;
import org.lwjgl.glfw.GLFWScrollCallback;

/**
 * Synthetic input delivered through the game window's installed GLFW callbacks, so it reaches everything that listens
 * there (Minecraft and in-game Dear ImGui backends alike). Virtual state is retained for client input polling;
 * optional overlay mixins also supply this state to targeted backends that poll GLFW directly.
 * Game thread only.
 */
public final class WindowInput {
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
        return active && windowHandle == Minecraft.getInstance().getWindow().getWindow();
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

    public static int mouseButtonState(int button) {
        return HELD_BUTTONS.contains(button) ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE;
    }

    public static int keyState(int key) {
        return HELD_KEYS.contains(key) ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE;
    }

    public static void moveTo(Minecraft minecraft, double x, double y) {
        long window = requireWindowCoordinates(minecraft, x, y);
        active = true;
        cursorX = x;
        cursorY = y;
        GLFWCursorPosCallback callback = GLFW.glfwSetCursorPosCallback(window, null);
        GLFW.glfwSetCursorPosCallback(window, callback);
        if (callback != null) {
            deliverSynthetic(() -> callback.invoke(window, x, y));
        }
    }

    public static void button(Minecraft minecraft, int button, boolean press, int modifiers) {
        if (button < GLFW.GLFW_MOUSE_BUTTON_1 || button > GLFW.GLFW_MOUSE_BUTTON_LAST) {
            throw new IllegalArgumentException("Mouse button must be 0.." + GLFW.GLFW_MOUSE_BUTTON_LAST);
        }
        long window = requireActiveWindow(minecraft);
        if (press) {
            HELD_BUTTONS.add(button);
        } else {
            HELD_BUTTONS.remove(button);
        }
        GLFWMouseButtonCallback callback = GLFW.glfwSetMouseButtonCallback(window, null);
        GLFW.glfwSetMouseButtonCallback(window, callback);
        if (callback != null) {
            deliverSynthetic(() -> callback.invoke(window, button, press ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, modifiers));
        }
    }

    public static void scroll(Minecraft minecraft, double horizontal, double vertical) {
        long window = requireActiveWindow(minecraft);
        GLFWScrollCallback callback = GLFW.glfwSetScrollCallback(window, null);
        GLFW.glfwSetScrollCallback(window, callback);
        if (callback != null) {
            deliverSynthetic(() -> callback.invoke(window, horizontal, vertical));
        }
    }

    public static void key(Minecraft minecraft, int key, int scanCode, boolean press, int modifiers) {
        if (key < GLFW.GLFW_KEY_SPACE || key > GLFW.GLFW_KEY_LAST) {
            throw new IllegalArgumentException("Key code must be a GLFW key between 32 and " + GLFW.GLFW_KEY_LAST);
        }
        long window = minecraft.getWindow().getWindow();
        active = true;
        if (press) {
            HELD_KEYS.add(key);
        } else {
            HELD_KEYS.remove(key);
        }
        GLFWKeyCallback callback = GLFW.glfwSetKeyCallback(window, null);
        GLFW.glfwSetKeyCallback(window, callback);
        if (callback != null) {
            deliverSynthetic(() -> callback.invoke(window, key, scanCode, press ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, modifiers));
        }
    }

    /** Like GLFW's own character input: the char-mods callback always, then the plain char callback when unmodified. */
    public static void typeCodePoint(Minecraft minecraft, int codePoint, int modifiers) {
        long window = minecraft.getWindow().getWindow();
        active = true;
        GLFWCharModsCallback charModsCallback = GLFW.glfwSetCharModsCallback(window, null);
        GLFW.glfwSetCharModsCallback(window, charModsCallback);
        GLFWCharCallback charCallback = GLFW.glfwSetCharCallback(window, null);
        GLFW.glfwSetCharCallback(window, charCallback);
        if (charModsCallback != null) {
            deliverSynthetic(() -> charModsCallback.invoke(window, codePoint, modifiers));
        }
        if (charCallback != null && deliversPlainCharacter(modifiers)) {
            deliverSynthetic(() -> charCallback.invoke(window, codePoint));
        }
    }

    static boolean deliversPlainCharacter(int modifiers) {
        return (modifiers & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_ALT)) == 0;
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
                key(minecraft, key, GLFW.glfwGetKeyScancode(key), false, 0);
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

    private static long requireActiveWindow(Minecraft minecraft) {
        if (!active) {
            throw new IllegalStateException("Move the window pointer with window.pointer before pressing buttons or scrolling");
        }
        return minecraft.getWindow().getWindow();
    }

    private static long requireWindowCoordinates(Minecraft minecraft, double x, double y) {
        long window = minecraft.getWindow().getWindow();
        int[] width = new int[1];
        int[] height = new int[1];
        GLFW.glfwGetWindowSize(window, width, height);
        if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0 || x >= width[0] || y >= height[0]) {
            throw new IllegalArgumentException(
                    "Window coordinates " + x + "," + y + " are outside the " + width[0] + "x" + height[0] + " game window");
        }
        return window;
    }
}
