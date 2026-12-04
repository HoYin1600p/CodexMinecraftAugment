package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.control.MouseGrabPolicy;
import com.hoyin1600p.cma.edition.screens.ScreenModifiers;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(InputConstants.class)
public abstract class InputConstantsModifiersMixin {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private static void cma$modifiers(Window window, int key, CallbackInfoReturnable<Boolean> callback) {
        Boolean down = ScreenModifiers.keyDown(key);
        if (down != null) callback.setReturnValue(down);
    }

    @Inject(method = "grabOrReleaseMouse", at = @At("HEAD"), cancellable = true)
    private static void cma$suppressCursorGrab(Window window, int mode, double x, double y, CallbackInfo callback) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean focused = minecraft != null && minecraft.isWindowActive();
        if (MouseGrabPolicy.shouldSuppress(focused, false)) {
            if (mode == GLFW.GLFW_CURSOR_NORMAL && window != null) {
                GLFW.glfwSetInputMode(window.handle(), GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
            }
            callback.cancel();
        }
    }
}
