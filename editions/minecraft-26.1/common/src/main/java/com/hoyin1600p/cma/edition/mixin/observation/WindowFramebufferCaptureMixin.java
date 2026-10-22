package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.ObservationService;
import com.hoyin1600p.cma.edition.observation.ObservationCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Presentation moved from GlDevice in 26.1 to GlSurface in 26.2. */
@Mixin(targets = ObservationCompat.WINDOW_PRESENTATION_CLASS)
public abstract class WindowFramebufferCaptureMixin {
    @Inject(method = ObservationCompat.WINDOW_PRESENTATION_METHOD,
            at = @At(value = "INVOKE", target = ObservationCompat.WINDOW_PRESENTATION_TARGET, remap = false))
    private void cma$captureCompositedFrame(CallbackInfo callback) {
        ObservationService.beforeBufferSwap();
    }
}
