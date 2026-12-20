package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererBenchmarkMixin {
    @Inject(
            method = "renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkLayerStart(
            RenderType type, double x, double y, double z, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
            CallbackInfo callback
    ) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerStart(type == RenderType.translucent());
        }
    }

    @Inject(
            method = "renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkLayerEnd(
            RenderType type, double x, double y, double z, Matrix4f frustumMatrix, Matrix4f projectionMatrix,
            CallbackInfo callback
    ) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerEnd();
        }
    }

    @Inject(
            method = "addRecentlyCompiledSection(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)V",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkRenderReady(SectionRenderDispatcher.RenderSection section, CallbackInfo callback) {
        BenchmarkInstrumentation.chunkRenderReady();
    }
}
