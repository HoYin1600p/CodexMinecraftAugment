package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.control.SyntheticScreenModifiers;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Screen.class)
public abstract class ScreenMixin {
    @Inject(method = "hasShiftDown", at = @At("HEAD"), cancellable = true)
    private static void cma$syntheticShiftDown(CallbackInfoReturnable<Boolean> callback) {
        if (SyntheticScreenModifiers.shiftDown()) {
            callback.setReturnValue(true);
        }
    }

    @Inject(method = "hasControlDown", at = @At("HEAD"), cancellable = true)
    private static void cma$syntheticControlDown(CallbackInfoReturnable<Boolean> callback) {
        if (SyntheticScreenModifiers.controlDown()) {
            callback.setReturnValue(true);
        }
    }

    @Inject(method = "hasAltDown", at = @At("HEAD"), cancellable = true)
    private static void cma$syntheticAltDown(CallbackInfoReturnable<Boolean> callback) {
        if (SyntheticScreenModifiers.altDown()) {
            callback.setReturnValue(true);
        }
    }
}
