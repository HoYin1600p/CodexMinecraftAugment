package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Times {@code ChunkSectionsToRender.renderGroup} calls. Note: when order-independent transparency
 * ({@code improvedTransparency}) is enabled, translucent draw work may execute in separate composite passes
 * outside this hook's direct scope.
 */
@Mixin(ChunkSectionsToRender.class)
abstract class ChunkSectionsToRenderBenchmarkMixin {
    @Inject(
            method = "renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZZ)V",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkLayerStart(
            ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler,
            GpuTextureView textureView, ChunkSectionsToRender.ImprovedFogTextures fogTextures,
            boolean forceWireframe, boolean renderDebug, CallbackInfo callback
    ) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerStart(group == ChunkSectionLayerGroup.TRANSLUCENT);
        }
    }

    @Inject(
            method = "renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZZ)V",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkLayerEnd(
            ChunkSectionLayerGroup group, RenderPass renderPass, GpuSampler sampler,
            GpuTextureView textureView, ChunkSectionsToRender.ImprovedFogTextures fogTextures,
            boolean forceWireframe, boolean renderDebug, CallbackInfo callback
    ) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.renderLayerEnd();
        }
    }
}
