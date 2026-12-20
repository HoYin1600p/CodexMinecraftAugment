package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineBenchmarkMixin {
    @Inject(method = "render", at = @At("HEAD"), require = 0)
    private void cma$benchmarkParticlesStart(
            PoseStack pose, MultiBufferSource.BufferSource buffers, LightTexture light, Camera camera,
            float partialTick, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleStart();
    }

    @Inject(method = "render", at = @At("RETURN"), require = 0)
    private void cma$benchmarkParticlesEnd(
            PoseStack pose, MultiBufferSource.BufferSource buffers, LightTexture light, Camera camera,
            float partialTick, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleEnd();
    }
}
