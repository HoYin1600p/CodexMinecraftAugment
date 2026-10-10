package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.api.ControlResult;
import com.hoyin1600p.cma.edition.control.ActionQueue;
import com.hoyin1600p.cma.edition.observation.ObservationService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Client-thread work is scheduled by the service when a completion originates on the HTTP thread. */
@Mixin(value = ActionQueue.class, remap = false)
public abstract class ActionQueueObservationMixin {
    @Inject(method = "notifyCompletion", at = @At("TAIL"))
    private void cma$observeActionCompletion(ControlResult result, CallbackInfo callback) {
        ObservationService.actionCompleted(result);
    }

    @Inject(method = "emergencyReset", at = @At("HEAD"))
    private void cma$resetObservationSession(CallbackInfoReturnable<Integer> callback) {
        ObservationService.requestReset();
    }
}
