package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.edition.benchmark.EditionBenchmarkService;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererBenchmarkMixin {
    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At("HEAD"), require = 0)
    private void cma$benchmarkRenderPassStart(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo callback) {
        EditionBenchmarkService.get().onRenderPassStart(Minecraft.getInstance());
    }

    @Inject(method = "render(Lnet/minecraft/client/DeltaTracker;Z)V", at = @At("RETURN"), require = 0)
    private void cma$benchmarkRenderPassEnd(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo callback) {
        EditionBenchmarkService.get().onRenderPassEnd(Minecraft.getInstance());
    }
}
