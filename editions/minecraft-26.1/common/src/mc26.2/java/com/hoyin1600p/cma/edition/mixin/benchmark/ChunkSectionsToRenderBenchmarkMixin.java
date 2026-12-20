package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.textures.GpuSampler;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkSectionsToRender.class)
abstract class ChunkSectionsToRenderBenchmarkMixin {
    @Inject(
            method = "renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkLayerStart(ChunkSectionLayerGroup group, GpuSampler sampler, CallbackInfo callback) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerStart(group == ChunkSectionLayerGroup.TRANSLUCENT);
        }
    }

    @Inject(
            method = "renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/blaze3d/textures/GpuSampler;)V",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkLayerEnd(ChunkSectionLayerGroup group, GpuSampler sampler, CallbackInfo callback) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerEnd();
        }
    }
}
