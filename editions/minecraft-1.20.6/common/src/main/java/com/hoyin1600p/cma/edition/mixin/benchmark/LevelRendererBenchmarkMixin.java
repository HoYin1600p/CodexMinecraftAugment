package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererBenchmarkMixin {
    @Inject(method = "renderSectionLayer", at = @At("HEAD"), require = 0)
    private void cma$benchmarkLayerStart(
            RenderType type, double x, double y, double z, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
            CallbackInfo callback
    ) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerStart(type == RenderType.translucent());
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"), require = 0)
    private void cma$benchmarkLayerEnd(
            RenderType type, double x, double y, double z, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
            CallbackInfo callback
    ) {
        BenchmarkInstrumentation.renderLayerEnd();
    }

    @Inject(method = "renderEntity", at = @At("HEAD"), require = 0)
    private void cma$benchmarkEntityStart(
            Entity entity, double x, double y, double z, float partialTick, PoseStack pose,
            MultiBufferSource buffers, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.entityStart();
    }

    @Inject(method = "renderEntity", at = @At("RETURN"), require = 0)
    private void cma$benchmarkEntityEnd(
            Entity entity, double x, double y, double z, float partialTick, PoseStack pose,
            MultiBufferSource buffers, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.entityEnd();
    }

    @Inject(method = "addRecentlyCompiledSection", at = @At("RETURN"), require = 0)
    private void cma$benchmarkRenderReady(SectionRenderDispatcher.RenderSection section, CallbackInfo callback) {
        BenchmarkInstrumentation.chunkRenderReady();
    }
}
