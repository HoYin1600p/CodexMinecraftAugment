package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Matrix4f;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererBenchmarkMixin {
    @Inject(method = "renderChunkLayer", at = @At("HEAD"), require = 0)
    private void cma$benchmarkLayerStart(
            RenderType type, PoseStack pose, double x, double y, double z, Matrix4f projection,
            CallbackInfo callback
    ) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerStart(type == RenderType.translucent());
        }
    }

    @Inject(method = "renderChunkLayer", at = @At("RETURN"), require = 0)
    private void cma$benchmarkLayerEnd(
            RenderType type, PoseStack pose, double x, double y, double z, Matrix4f projection,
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

    @Inject(method = "addRecentlyCompiledChunk", at = @At("RETURN"), require = 0)
    private void cma$benchmarkRenderReady(ChunkRenderDispatcher.RenderChunk chunk, CallbackInfo callback) {
        BenchmarkInstrumentation.chunkRenderReady();
    }
}
