package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import java.util.function.Predicate;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
abstract class ParticleEngineBenchmarkMixin {
    @Inject(method = "render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At("HEAD"), require = 0, remap = false)
    private void cma$benchmarkParticlesStart(
            LightTexture light, Camera camera, float partialTick, Frustum frustum,
            Predicate<ParticleRenderType> renderTypePredicate, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleStart();
    }

    @Inject(method = "render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At("RETURN"), require = 0, remap = false)
    private void cma$benchmarkParticlesEnd(
            LightTexture light, Camera camera, float partialTick, Frustum frustum,
            Predicate<ParticleRenderType> renderTypePredicate, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.particleEnd();
    }
}
