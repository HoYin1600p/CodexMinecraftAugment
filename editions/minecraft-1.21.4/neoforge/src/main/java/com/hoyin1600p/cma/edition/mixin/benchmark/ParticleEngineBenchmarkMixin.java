package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Predicate;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineBenchmarkMixin {
    @Inject(
            method = "render(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At("HEAD"),
            remap = false,
            require = 0
    )
    private void cma$benchmarkParticlesStart(
            Camera camera, float partialTick, MultiBufferSource.BufferSource buffers,
            Frustum frustum, Predicate<ParticleRenderType> renderTypePredicate, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleStart();
    }

    @Inject(
            method = "render(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At("RETURN"),
            remap = false,
            require = 0
    )
    private void cma$benchmarkParticlesEnd(
            Camera camera, float partialTick, MultiBufferSource.BufferSource buffers,
            Frustum frustum, Predicate<ParticleRenderType> renderTypePredicate, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleEnd();
    }
}
