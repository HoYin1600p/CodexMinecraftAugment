package com.hoyin1600p.cma.edition.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLVideo;

import java.util.HashMap;
import java.util.Map;

/**
 * Windowing and raw input accessors for the SDL-based client (Minecraft 26.4+, which adds a repeat flag to KeyEvent).
 * Action arguments keep the numbering of the earlier versions so scripts run unchanged: GLFW key codes, GLFW modifier
 * bits (Shift=1, Control=2, Alt=4, Super=8) and zero-based mouse buttons (left, right, middle, ...). This class
 * converts them to SDL scancodes, SDL key modifiers and one-based SDL buttons. Selected by the build.
 */
public final class WindowCompat {
    /** Smallest and largest key code accepted by the raw key actions (the GLFW range, as in earlier versions). */
    public static final int KEY_MIN = 32;
    public static final int KEY_MAX = 348;
    public static final String KEY_CODE_NAME = "GLFW key code";
    public static final String WINDOW_SYSTEM = "sdl";

    private static final int GLFW_MOD_SHIFT = 1;
    private static final int GLFW_MOD_CONTROL = 2;
    private static final int GLFW_MOD_ALT = 4;
    private static final int GLFW_MOD_SUPER = 8;

    private static final Map<Integer, Integer> GLFW_TO_SCANCODE = new HashMap<>();
    private static final Map<Integer, Integer> SCANCODE_TO_GLFW = new HashMap<>();

    static {
        map(32, 44); // space
        map(39, 52); // apostrophe
        map(44, 54); // comma
        map(45, 45); // minus
        map(46, 55); // period
        map(47, 56); // slash
        map(48, 39); // 0
        for (int digit = 1; digit <= 9; digit++) {
            map(48 + digit, 29 + digit);
        }
        map(59, 51); // semicolon
        map(61, 46); // equal
        for (int letter = 0; letter < 26; letter++) {
            map(65 + letter, 4 + letter);
        }
        map(91, 47); // left bracket
        map(92, 49); // backslash
        map(93, 48); // right bracket
        map(96, 53); // grave accent
        map(256, 41); // escape
        map(257, 40); // enter
        map(258, 43); // tab
        map(259, 42); // backspace
        map(260, 73); // insert
        map(261, 76); // delete
        map(262, 79); // right
        map(263, 80); // left
        map(264, 81); // down
        map(265, 82); // up
        map(266, 75); // page up
        map(267, 78); // page down
        map(268, 74); // home
        map(269, 77); // end
        map(280, 57); // caps lock
        map(281, 71); // scroll lock
        map(282, 83); // num lock
        map(283, 70); // print screen
        map(284, 72); // pause
        for (int function = 0; function < 12; function++) {
            map(290 + function, 58 + function); // F1..F12
        }
        for (int function = 0; function < 12; function++) {
            map(302 + function, 104 + function); // F13..F24
        }
        map(320, 98); // keypad 0
        for (int digit = 1; digit <= 9; digit++) {
            map(320 + digit, 88 + digit);
        }
        map(330, 99); // keypad decimal
        map(331, 84); // keypad divide
        map(332, 85); // keypad multiply
        map(333, 86); // keypad subtract
        map(334, 87); // keypad add
        map(335, 88); // keypad enter
        map(336, 103); // keypad equal
        map(340, 225); // left shift
        map(341, 224); // left control
        map(342, 226); // left alt
        map(343, 227); // left super
        map(344, 229); // right shift
        map(345, 228); // right control
        map(346, 230); // right alt
        map(347, 231); // right super
        map(348, 101); // menu
    }

    private WindowCompat() {
    }

    private static void map(int glfwKey, int scanCode) {
        GLFW_TO_SCANCODE.put(glfwKey, scanCode);
        SCANCODE_TO_GLFW.put(scanCode, glfwKey);
    }

    /** True while an OpenGL context is current on this thread. */
    public static boolean hasOpenGlContext() {
        return SDLVideo.SDL_GL_GetCurrentContext() != 0;
    }

    public static boolean isIconified(Minecraft minecraft) {
        return minecraft.getWindow().isIconified();
    }

    /** Framebuffer size in pixels as {width, height}. */
    public static int[] framebufferSize(Window window) {
        Window.FramebufferSize size = window.queryFramebufferSize();
        return new int[]{size.width(), size.height()};
    }

    /** Window size in screen coordinates as {width, height}. */
    public static int[] windowSize(Window window) {
        return new int[]{window.getScreenWidth(), window.getScreenHeight()};
    }

    /** The window reports fullscreen through SDL; the option covers borderless fullscreen that SDL does not flag. */
    public static boolean isFullscreen(Minecraft minecraft) {
        long flags = SDLVideo.SDL_GetWindowFlags(minecraft.getWindow().handle());
        return (flags & SDLVideo.SDL_WINDOW_FULLSCREEN) != 0 || minecraft.options.fullscreen().get();
    }

    public static void setFullscreen(Minecraft minecraft, boolean enabled) {
        minecraft.options.fullscreen().set(enabled);
        minecraft.getWindow().setFullscreen(enabled);
    }

    /** Whether the contract key (a GLFW key code) is physically held. */
    public static boolean isKeyDown(Minecraft minecraft, int glfwKey) {
        return InputConstants.isKeyDown(scanCodeOf(glfwKey));
    }

    /** A key event for a contract key code; the platform scan code is derived from the key and the argument ignored. */
    public static KeyEvent keyEvent(int glfwKey, int scanCode, int glfwModifiers) {
        return keyEventForScanCode(scanCodeOf(glfwKey), glfwModifiers);
    }

    /** A key event for a native key object (from {@link InputConstants#getKey(String)}, whose value is a scancode). */
    public static KeyEvent keyEvent(InputConstants.Key key, int glfwModifiers) {
        return keyEventForScanCode(key.getValue(), glfwModifiers);
    }

    private static KeyEvent keyEventForScanCode(int scanCode, int glfwModifiers) {
        int keyCode = SDLKeyboard.SDL_GetKeyFromScancode(scanCode, (short) 0, false);
        return new KeyEvent(scanCode, keyCode, nativeModifiers(glfwModifiers), false);
    }

    /** The SDL scancode for a GLFW key code. */
    public static int scanCodeOf(int glfwKey) {
        Integer scanCode = GLFW_TO_SCANCODE.get(glfwKey);
        if (scanCode == null) {
            throw new IllegalArgumentException("GLFW key code " + glfwKey + " has no SDL scancode in this Minecraft version");
        }
        return scanCode;
    }

    /** The scan code of an event, for the input trace. */
    public static int scanCode(KeyEvent event) {
        return event.key();
    }

    /** The SDL key code of an event, for the input trace. */
    public static int keyCode(KeyEvent event) {
        return event.keycode();
    }

    /** A mouse button info for a contract button (zero-based GLFW order: left, right, middle, then extra buttons). */
    public static MouseButtonInfo mouseButton(int glfwButton, int glfwModifiers) {
        return new MouseButtonInfo(nativeButton(glfwButton), nativeModifiers(glfwModifiers));
    }

    /** A mouse button info for a native mouse key object, whose value is already an SDL button. */
    public static MouseButtonInfo mouseButton(InputConstants.Key key, int glfwModifiers) {
        return new MouseButtonInfo(key.getValue(), nativeModifiers(glfwModifiers));
    }

    /** The one-based SDL button for a zero-based GLFW button. */
    public static int nativeButton(int glfwButton) {
        return switch (glfwButton) {
            case 0 -> InputConstants.MOUSE_BUTTON_LEFT;
            case 1 -> InputConstants.MOUSE_BUTTON_RIGHT;
            case 2 -> InputConstants.MOUSE_BUTTON_MIDDLE;
            default -> glfwButton + 1;
        };
    }

    /** SDL key modifier bits for GLFW modifier bits. */
    public static int nativeModifiers(int glfwModifiers) {
        int modifiers = 0;
        if ((glfwModifiers & GLFW_MOD_SHIFT) != 0) modifiers |= InputConstants.MOD_SHIFT;
        if ((glfwModifiers & GLFW_MOD_CONTROL) != 0) modifiers |= InputConstants.MOD_CONTROL;
        if ((glfwModifiers & GLFW_MOD_ALT) != 0) modifiers |= InputConstants.MOD_ALT;
        if ((glfwModifiers & GLFW_MOD_SUPER) != 0) modifiers |= InputConstants.MOD_SUPER;
        return modifiers;
    }

    public static boolean isKeyboardKey(InputConstants.Key key) {
        return key.getType() == InputConstants.Type.KEYBOARD;
    }

    public static boolean isMouseKey(InputConstants.Key key) {
        return key.getType() == InputConstants.Type.MOUSE;
    }

    public static InputConstants.Key keyboardKey(int nativeKey) {
        return InputConstants.Type.KEYBOARD.getOrCreate(nativeKey);
    }

    /** Converts an SDL scancode reported by the client to the contract (GLFW) numbering; unmapped codes pass through. */
    public static int toContractKey(int nativeKey) {
        return SCANCODE_TO_GLFW.getOrDefault(nativeKey, nativeKey);
    }

    /** Converts SDL key modifier bits reported by the client to the contract (GLFW) bits. */
    public static int toContractModifiers(int nativeModifiers) {
        int modifiers = 0;
        if ((nativeModifiers & InputConstants.MOD_SHIFT) != 0) modifiers |= GLFW_MOD_SHIFT;
        if ((nativeModifiers & InputConstants.MOD_CONTROL) != 0) modifiers |= GLFW_MOD_CONTROL;
        if ((nativeModifiers & InputConstants.MOD_ALT) != 0) modifiers |= GLFW_MOD_ALT;
        if ((nativeModifiers & InputConstants.MOD_SUPER) != 0) modifiers |= GLFW_MOD_SUPER;
        return modifiers;
    }
}
