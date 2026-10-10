package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.ScreenModifiers;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(InputConstants.class)
public abstract class InputConstantsModifiersMixin {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private static void cma$modifiers(Window window, int key, CallbackInfoReturnable<Boolean> callback) {
        Boolean down = ScreenModifiers.keyDown(key);
        if (down != null) callback.setReturnValue(down);
    }
}
