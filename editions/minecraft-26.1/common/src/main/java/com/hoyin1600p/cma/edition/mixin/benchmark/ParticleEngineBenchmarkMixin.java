package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineBenchmarkMixin {
    @Inject(method = "extract", at = @At("HEAD"), require = 0)
    private void cma$benchmarkParticlesStart(
            ParticlesRenderState renderState, Frustum frustum, Camera camera, float partialTick,
            CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleStart();
    }

    @Inject(method = "extract", at = @At("RETURN"), require = 0)
    private void cma$benchmarkParticlesEnd(
            ParticlesRenderState renderState, Frustum frustum, Camera camera, float partialTick,
            CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleEnd();
    }
}
