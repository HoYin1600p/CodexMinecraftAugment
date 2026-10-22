package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.ObservationService;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Read the composited framebuffer immediately before the 1.18.2 buffer swap. */
@Mixin(net.minecraft.client.Minecraft.class)
public abstract class WindowFramebufferCaptureMixin {
    @Inject(method = "runTick",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay()V"))
    private void cma$captureCompositedFrame(boolean renderLevel, CallbackInfo callback) {
        ObservationService.beforeBufferSwap();
    }
}
