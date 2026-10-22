package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.client.WindowCompat;
import com.hoyin1600p.cma.edition.screens.ScreenModifiers;
import com.mojang.blaze3d.platform.InputConstants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Minecraft 26.3 polls keys without a window argument (SDL keyboard state), keyed by scancode. */
@Mixin(InputConstants.class)
public abstract class InputConstantsModifiersMixin {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private static void cma$modifiers(int key, CallbackInfoReturnable<Boolean> callback) {
        Boolean down = ScreenModifiers.keyDown(WindowCompat.toContractKey(key));
        if (down != null) callback.setReturnValue(down);
    }
}
