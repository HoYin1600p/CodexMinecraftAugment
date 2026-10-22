package com.hoyin1600p.cma.edition.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;

/**
 * Windowing and raw input accessors for the GLFW-based client (Minecraft 26.1 and 26.2). Action arguments always use
 * GLFW key codes, GLFW modifier bits and zero-based mouse buttons; here they are already the native values.
 * Selected by the build.
 */
public final class WindowCompat {
    /** Smallest and largest key code accepted by the raw key actions. */
    public static final int KEY_MIN = GLFW.GLFW_KEY_SPACE;
    public static final int KEY_MAX = GLFW.GLFW_KEY_LAST;
    public static final String KEY_CODE_NAME = "GLFW key code";
    public static final String WINDOW_SYSTEM = "glfw";

    private WindowCompat() {
    }

    /** True while an OpenGL context is current on this thread. */
    public static boolean hasOpenGlContext() {
        return GLFW.glfwGetCurrentContext() != 0;
    }

    public static boolean isIconified(Minecraft minecraft) {
        return GLFW.glfwGetWindowAttrib(minecraft.getWindow().handle(), GLFW.GLFW_ICONIFIED) != 0;
    }

    /** Framebuffer size in pixels as {width, height}. */
    public static int[] framebufferSize(Window window) {
        int[] widths = new int[1];
        int[] heights = new int[1];
        GLFW.glfwGetFramebufferSize(window.handle(), widths, heights);
        return new int[]{widths[0], heights[0]};
    }

    /** Window size in screen coordinates as {width, height}. */
    public static int[] windowSize(Window window) {
        int[] widths = new int[1];
        int[] heights = new int[1];
        GLFW.glfwGetWindowSize(window.handle(), widths, heights);
        return new int[]{widths[0], heights[0]};
    }

    public static boolean isFullscreen(Minecraft minecraft) {
        return minecraft.getWindow().isFullscreen();
    }

    public static void setFullscreen(Minecraft minecraft, boolean enabled) {
        minecraft.options.fullscreen().set(enabled);
        if (minecraft.getWindow().isFullscreen() != enabled) {
            minecraft.getWindow().toggleFullScreen();
        }
    }

    /** Whether the contract key (a GLFW key code) is physically held. */
    public static boolean isKeyDown(Minecraft minecraft, int glfwKey) {
        return InputConstants.isKeyDown(minecraft.getWindow(), glfwKey);
    }

    /** A key event for a contract key code and the given platform scan code (0 when unknown). */
    public static KeyEvent keyEvent(int glfwKey, int scanCode, int glfwModifiers) {
        return new KeyEvent(glfwKey, scanCode, glfwModifiers);
    }

    /** A key event for a native key object (from {@link InputConstants#getKey(String)}). */
    public static KeyEvent keyEvent(InputConstants.Key key, int glfwModifiers) {
        return new KeyEvent(key.getValue(), scanCodeOf(key.getValue()), glfwModifiers);
    }

    public static int scanCodeOf(int glfwKey) {
        return GLFW.glfwGetKeyScancode(glfwKey);
    }

    /** The scan code of an event, for the input trace. */
    public static int scanCode(KeyEvent event) {
        return event.scancode();
    }

    public static MouseButtonInfo mouseButton(int glfwButton, int glfwModifiers) {
        return new MouseButtonInfo(glfwButton, glfwModifiers);
    }

    /** A mouse button info for a native mouse key object. */
    public static MouseButtonInfo mouseButton(InputConstants.Key key, int glfwModifiers) {
        return new MouseButtonInfo(key.getValue(), glfwModifiers);
    }

    /** The key code of an event in the client's own numbering, for the input trace. */
    public static int keyCode(KeyEvent event) {
        return event.key();
    }

    public static int nativeModifiers(int glfwModifiers) {
        return glfwModifiers;
    }

    public static boolean isKeyboardKey(InputConstants.Key key) {
        return key.getType() == InputConstants.Type.KEYSYM;
    }

    public static boolean isMouseKey(InputConstants.Key key) {
        return key.getType() == InputConstants.Type.MOUSE;
    }

    public static InputConstants.Key keyboardKey(int nativeKey) {
        return InputConstants.Type.KEYSYM.getOrCreate(nativeKey);
    }

    /** Converts a key code reported by the client to the contract (GLFW) numbering. */
    public static int toContractKey(int nativeKey) {
        return nativeKey;
    }

    /** Converts a modifier mask reported by the client to the contract (GLFW) bits. */
    public static int toContractModifiers(int nativeModifiers) {
        return nativeModifiers;
    }
}
