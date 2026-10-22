package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.SyntheticModifiers;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MouseHandler.class)
public abstract class MouseObservationInputMixin {
    @Inject(method = "xpos", at = @At("HEAD"), cancellable = true)
    private void cma$observeHoverX(CallbackInfoReturnable<Double> callback) {
        Double x = SyntheticModifiers.windowX();
        if (x != null) callback.setReturnValue(x);
    }

    @Inject(method = "ypos", at = @At("HEAD"), cancellable = true)
    private void cma$observeHoverY(CallbackInfoReturnable<Double> callback) {
        Double y = SyntheticModifiers.windowY();
        if (y != null) callback.setReturnValue(y);
    }
}
