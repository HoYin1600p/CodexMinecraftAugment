package com.hoyin1600p.cma.edition.mixin.input;

import com.hoyin1600p.cma.edition.input.WindowInput;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.nio.DoubleBuffer;

/**
 * Optional overlay GLFW polling hooks. Virtual input applies only to the controlled game window;
 * releasing window input restores native polling. Interface static helpers are not injection targets.
 */
@Pseudo
@Mixin(targets = {
        "com.moulberry.axiom.editor.CustomImGuiImplGlfw",
        "com.moulberry.axiom.editor.EditorUI",
        "com.moulberry.axiom.editor.keybinds.Keybind",
        "com.moulberry.axiom.utils.InputHelper",
        "com.moulberry.axiom.VersionUtilsClient",
        "com.moulberry.axiom.editor.windows.KeybindsWindow",
        "com.moulberry.axiom.screen.CreativeColourScreen",
        "com.moulberry.lattice.widget.KeybindButton",
        "imgui.glfw.ImGuiImplGlfw"
}, remap = false)
abstract class AxiomImGuiGlfwPollMixin {
    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetCursorPos(J[D[D)V", remap = false))
    private static void cma$virtualCursorPosition(long window, double[] x, double[] y) {
        if (WindowInput.controls(window)) {
            if (x != null) x[0] = WindowInput.cursorX();
            if (y != null) y[0] = WindowInput.cursorY();
        } else {
            GLFW.glfwGetCursorPos(window, x, y);
        }
    }

    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetCursorPos(JLjava/nio/DoubleBuffer;Ljava/nio/DoubleBuffer;)V", remap = false))
    private static void cma$virtualCursorBuffers(long window, DoubleBuffer x, DoubleBuffer y) {
        if (WindowInput.controls(window)) {
            if (x != null) x.put(x.position(), WindowInput.cursorX());
            if (y != null) y.put(y.position(), WindowInput.cursorY());
        } else {
            GLFW.glfwGetCursorPos(window, x, y);
        }
    }

    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetMouseButton(JI)I", remap = false))
    private static int cma$virtualMouseButton(long window, int button) {
        return WindowInput.controls(window) ? (WindowInput.buttonHeld(button) ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE) : GLFW.glfwGetMouseButton(window, button);
    }

    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetKey(JI)I", remap = false))
    private static int cma$virtualKey(long window, int key) {
        return WindowInput.controls(window) ? (WindowInput.keyHeld(key) ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE) : GLFW.glfwGetKey(window, key);
    }

    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetWindowAttrib(JI)I", remap = false))
    private static int cma$virtualFocus(long window, int attribute) {
        if (attribute == GLFW.GLFW_FOCUSED && WindowInput.controls(window)) return GLFW.GLFW_TRUE;
        return GLFW.glfwGetWindowAttrib(window, attribute);
    }
}
