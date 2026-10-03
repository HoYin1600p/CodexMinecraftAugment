package com.hoyin1600p.cma.mixin;
import com.hoyin1600p.cma.control.BackgroundInput;
import com.hoyin1600p.cma.control.SyntheticScreenModifiers;
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(InputConstants.class)
public abstract class BackgroundInputConstantsMixin {
    @Inject(method="isKeyDown",at=@At("HEAD"),cancellable=true)
    private static void cma$isolatedKey(long window,int key,CallbackInfoReturnable<Boolean> ci) {
        if (BackgroundInput.ownsWindow(window)) {
            ci.setReturnValue(BackgroundInput.virtualKeyDown(window,key));
        } else if (BackgroundInput.rawKeyDown(window,key)) {
            ci.setReturnValue(true);
        } else {
            Boolean override = SyntheticScreenModifiers.keyDownOverride(key);
            if (override != null) {
                var minecraft = net.minecraft.client.Minecraft.getInstance();
                if (minecraft != null && minecraft.isSameThread() && minecraft.getWindow().getWindow() == window) {
                    ci.setReturnValue(override);
                }
            }
        }
    }
    @Inject(method="grabOrReleaseMouse",at=@At("HEAD"),cancellable=true)
    private static void cma$noCursorWarp(long window,int mode,double x,double y,CallbackInfo ci) {
        if (BackgroundInput.ownsWindow(window)) {
            if (mode==GLFW.GLFW_CURSOR_NORMAL) GLFW.glfwSetInputMode(window,GLFW.GLFW_CURSOR,GLFW.GLFW_CURSOR_NORMAL);
            ci.cancel();
        }
    }
}
