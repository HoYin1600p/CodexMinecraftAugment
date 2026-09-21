package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.control.RenderHoverLease;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MouseHandler.class)
public abstract class MouseHandlerHoverMixin {
    @Inject(method = "xpos", at = @At("HEAD"), cancellable = true)
    private void cma$hoverX(CallbackInfoReturnable<Double> callback) {
        Double x = RenderHoverLease.mouseX();
        if (x == null) x = com.hoyin1600p.cma.control.BackgroundInput.mouseX();
        if (x != null) callback.setReturnValue(x);
    }
    @Inject(method = "ypos", at = @At("HEAD"), cancellable = true)
    private void cma$hoverY(CallbackInfoReturnable<Double> callback) {
        Double y = RenderHoverLease.mouseY();
        if (y == null) y = com.hoyin1600p.cma.control.BackgroundInput.mouseY();
        if (y != null) callback.setReturnValue(y);
    }
}
