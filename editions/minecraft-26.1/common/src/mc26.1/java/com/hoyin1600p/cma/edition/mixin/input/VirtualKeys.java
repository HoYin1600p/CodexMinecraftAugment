package com.hoyin1600p.cma.edition.mixin.input;

import com.hoyin1600p.cma.edition.input.OwnedInput;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(InputConstants.class)
public abstract class VirtualKeys {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private static void cma$held(Window window, int key, CallbackInfoReturnable<Boolean> callback) {
        if (OwnedInput.keyDown(window.handle(), key)) callback.setReturnValue(true);
    }
}
