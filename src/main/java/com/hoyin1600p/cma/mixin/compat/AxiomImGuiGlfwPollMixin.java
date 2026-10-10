package com.hoyin1600p.cma.mixin.compat;

import com.hoyin1600p.cma.control.WindowInput;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Axiom's Dear ImGui backend polls GLFW every frame for the cursor, buttons, keys and focus, which would override
 * CMA's callback-delivered window input; its in-game keybinds poll GLFW keys directly too. While CMA window input is
 * active, these polls read its virtual state. The classes below were found by scanning axiom-6.0.5 for GLFW poll
 * call sites. Polls inside the static methods of the Axiom interfaces Tool ({@code isShiftDown}) and BuilderTool
 * ({@code calculateDirection}, {@code handleMoveableBlockBuffer}) are still not covered: Mixin rejects injectors in
 * interface mixins ("Injector in interface is unsupported").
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
        "com.moulberry.lattice.widget.KeybindButton"
}, remap = false)
abstract class AxiomImGuiGlfwPollMixin {
    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetCursorPos(J[D[D)V", remap = false))
    private void cma$virtualCursorPosition(long window, double[] x, double[] y) {
        if (WindowInput.controls(window)) {
            x[0] = WindowInput.cursorX();
            y[0] = WindowInput.cursorY();
        } else {
            GLFW.glfwGetCursorPos(window, x, y);
        }
    }

    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetMouseButton(JI)I", remap = false))
    private int cma$virtualMouseButton(long window, int button) {
        return WindowInput.controls(window) ? WindowInput.mouseButtonState(button) : GLFW.glfwGetMouseButton(window, button);
    }

    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetKey(JI)I", remap = false))
    private int cma$virtualKey(long window, int key) {
        return WindowInput.controls(window) ? WindowInput.keyState(key) : GLFW.glfwGetKey(window, key);
    }

    @Redirect(method = "*", require = 0, remap = false,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwGetWindowAttrib(JI)I", remap = false))
    private int cma$virtualFocus(long window, int attribute) {
        if (attribute == GLFW.GLFW_FOCUSED && WindowInput.controls(window)) {
            return GLFW.GLFW_TRUE;
        }
        return GLFW.glfwGetWindowAttrib(window, attribute);
    }
}
