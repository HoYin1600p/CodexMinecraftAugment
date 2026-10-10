package com.hoyin1600p.cma.edition.input;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWCharCallback;
import org.lwjgl.glfw.GLFWCharModsCallback;
import org.lwjgl.glfw.GLFWCursorPosCallback;
import org.lwjgl.glfw.GLFWKeyCallback;
import org.lwjgl.glfw.GLFWMouseButtonCallback;
import org.lwjgl.glfw.GLFWScrollCallback;

/**
 * Delivers synthetic window input through the game window's installed GLFW callbacks (Minecraft 26.1 and 26.2), so it
 * reaches everything that listens there. Arguments use the contract numbering, which is GLFW's. Selected by the build.
 */
public final class WindowEvents {
    public static final int MOUSE_BUTTON_LAST = GLFW.GLFW_MOUSE_BUTTON_LAST;

    private WindowEvents() {
    }

    public static void cursor(Minecraft minecraft, double x, double y, double previousX, double previousY) {
        long window = minecraft.getWindow().handle();
        GLFWCursorPosCallback callback = GLFW.glfwSetCursorPosCallback(window, null);
        GLFW.glfwSetCursorPosCallback(window, callback);
        if (callback != null) {
            WindowInput.deliverSynthetic(() -> callback.invoke(window, x, y));
        }
    }

    public static void button(Minecraft minecraft, int button, boolean press, int modifiers) {
        long window = minecraft.getWindow().handle();
        GLFWMouseButtonCallback callback = GLFW.glfwSetMouseButtonCallback(window, null);
        GLFW.glfwSetMouseButtonCallback(window, callback);
        if (callback != null) {
            WindowInput.deliverSynthetic(() -> callback.invoke(window, button, press ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, modifiers));
        }
    }

    public static void scroll(Minecraft minecraft, double horizontal, double vertical) {
        long window = minecraft.getWindow().handle();
        GLFWScrollCallback callback = GLFW.glfwSetScrollCallback(window, null);
        GLFW.glfwSetScrollCallback(window, callback);
        if (callback != null) {
            WindowInput.deliverSynthetic(() -> callback.invoke(window, horizontal, vertical));
        }
    }

    public static void key(Minecraft minecraft, int key, int scanCode, boolean press, int modifiers) {
        long window = minecraft.getWindow().handle();
        GLFWKeyCallback callback = GLFW.glfwSetKeyCallback(window, null);
        GLFW.glfwSetKeyCallback(window, callback);
        if (callback != null) {
            WindowInput.deliverSynthetic(() -> callback.invoke(window, key, scanCode, press ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, modifiers));
        }
    }

    /** Like GLFW's own character input: the char-mods callback always, then the plain char callback when unmodified. */
    public static void character(Minecraft minecraft, int codePoint, int modifiers) {
        long window = minecraft.getWindow().handle();
        GLFWCharModsCallback charModsCallback = GLFW.glfwSetCharModsCallback(window, null);
        GLFW.glfwSetCharModsCallback(window, charModsCallback);
        GLFWCharCallback charCallback = GLFW.glfwSetCharCallback(window, null);
        GLFW.glfwSetCharCallback(window, charCallback);
        if (charModsCallback != null) {
            WindowInput.deliverSynthetic(() -> charModsCallback.invoke(window, codePoint, modifiers));
        }
        if (charCallback != null && WindowInput.deliversPlainCharacter(modifiers)) {
            WindowInput.deliverSynthetic(() -> charCallback.invoke(window, codePoint));
        }
    }
}
