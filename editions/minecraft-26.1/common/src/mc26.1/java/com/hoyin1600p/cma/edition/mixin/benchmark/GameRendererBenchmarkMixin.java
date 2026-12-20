package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.edition.benchmark.EditionBenchmarkService;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Starts CPU timing at {@code GameRenderer.update} HEAD so {@code update}, {@code extract}, and {@code render}
 * are covered, while keeping GPU timer queries strictly around {@code GameRenderer.render}.
 */
@Mixin(GameRenderer.class)
abstract class GameRendererBenchmarkMixin {
    @Inject(method = "update(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At("HEAD"), require = 0)
    private void cma$benchmarkRenderCpuStart(DeltaTracker deltaTracker, boolean tick, CallbackInfo callback) {
        EditionBenchmarkService.get().onRenderCpuStart(Minecraft.getInstance());
    }

    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At("HEAD"), require = 0)
    private void cma$benchmarkRenderGpuStart(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo callback) {
        EditionBenchmarkService.get().onRenderGpuStart(Minecraft.getInstance());
    }

    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At("RETURN"), require = 0)
    private void cma$benchmarkRenderPassEnd(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo callback) {
        Minecraft minecraft = Minecraft.getInstance();
        EditionBenchmarkService service = EditionBenchmarkService.get();
        service.onRenderGpuEnd(minecraft);
        service.onRenderCpuEnd(minecraft);
    }
}
