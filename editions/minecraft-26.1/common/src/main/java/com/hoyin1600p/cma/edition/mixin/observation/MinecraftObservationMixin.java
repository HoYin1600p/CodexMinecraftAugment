package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.ObservationService;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftObservationMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void cma$pollObservations(CallbackInfo callback) {
        ObservationService.clientTick((Minecraft) (Object) this);
    }

    @Inject(method = "runTick", at = @At("HEAD"))
    private void cma$beginObservationFrame(boolean advanceGameTime, CallbackInfo callback) {
        ObservationService.renderStart((Minecraft) (Object) this);
    }

    @Inject(method = "runTick", at = @At("TAIL"))
    private void cma$endObservationFrame(boolean advanceGameTime, CallbackInfo callback) {
        ObservationService.renderEnd((Minecraft) (Object) this);
    }
}
