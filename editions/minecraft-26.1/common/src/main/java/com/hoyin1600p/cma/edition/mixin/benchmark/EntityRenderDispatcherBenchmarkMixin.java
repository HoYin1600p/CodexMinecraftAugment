package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherBenchmarkMixin {
    @Inject(method = "submit", at = @At("HEAD"), require = 0)
    private void cma$benchmarkEntityStart(
            EntityRenderState state, CameraRenderState camera, double x, double y, double z,
            PoseStack pose, SubmitNodeCollector collector, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.entityStart();
    }

    @Inject(method = "submit", at = @At("RETURN"), require = 0)
    private void cma$benchmarkEntityEnd(
            EntityRenderState state, CameraRenderState camera, double x, double y, double z,
            PoseStack pose, SubmitNodeCollector collector, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.entityEnd();
    }
}
