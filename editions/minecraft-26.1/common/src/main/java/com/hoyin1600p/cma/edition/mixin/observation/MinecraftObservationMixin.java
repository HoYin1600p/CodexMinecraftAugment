package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.benchmark.EditionBenchmarkService;
import com.hoyin1600p.cma.edition.observation.ObservationService;
import com.hoyin1600p.cma.observation.RenderedTextLog;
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
        RenderedTextLog.frameStart();
        Minecraft minecraft = (Minecraft) (Object) this;
        ObservationService.renderStart(minecraft);
        if (!ObservationService.isIconified(minecraft)) {
            EditionBenchmarkService.get().onFrameInterval(minecraft);
        }
    }

    @Inject(method = "runTick", at = @At("TAIL"))
    private void cma$endObservationFrame(boolean advanceGameTime, CallbackInfo callback) {
        RenderedTextLog.frameEnd();
        Minecraft minecraft = (Minecraft) (Object) this;
        ObservationService.renderEnd(minecraft);
        EditionBenchmarkService.get().onFrameEnd(minecraft);
    }
}
