package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.control.MouseGrabPolicy;
import com.hoyin1600p.cma.edition.client.WindowCompat;
import com.hoyin1600p.cma.edition.screens.ScreenModifiers;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLMouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Minecraft 26.3 polls keys without a window argument (SDL keyboard state), keyed by scancode. */
@Mixin(InputConstants.class)
public abstract class InputConstantsModifiersMixin {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private static void cma$modifiers(int key, CallbackInfoReturnable<Boolean> callback) {
        Boolean down = ScreenModifiers.keyDown(WindowCompat.toContractKey(key));
        if (down != null) callback.setReturnValue(down);
    }

    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private static void cma$suppressGrabMouse(Window window, double x, double y, CallbackInfo callback) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean focused = minecraft != null && minecraft.isWindowActive();
        if (MouseGrabPolicy.shouldSuppress(focused, false)) {
            callback.cancel();
        }
    }

    @Inject(method = "releaseMouse", at = @At("HEAD"), cancellable = true)
    private static void cma$suppressReleaseWarp(Window window, double x, double y, CallbackInfo callback) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean focused = minecraft != null && minecraft.isWindowActive();
        if (MouseGrabPolicy.shouldSuppress(focused, false)) {
            if (window != null) {
                SDLMouse.SDL_SetWindowRelativeMouseMode(window.handle(), false);
            }
            callback.cancel();
        }
    }
}
