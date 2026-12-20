package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class SectionRenderDispatcherUploadMixin {
    @Inject(
            method = "upload(Ljava/util/Map;Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkUploadQueued(
            Map<ChunkSectionLayer, MeshData> layers, CompiledSectionMesh mesh,
            CallbackInfoReturnable<CompletableFuture<Void>> callback
    ) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.uploadQueued();
        }
    }

    @Inject(
            method = "upload(Ljava/util/Map;Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;)Ljava/util/concurrent/CompletableFuture;",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkUploadCompleted(
            Map<ChunkSectionLayer, MeshData> layers, CompiledSectionMesh mesh,
            CallbackInfoReturnable<CompletableFuture<Void>> callback
    ) {
        CompletableFuture<Void> future = callback.getReturnValue();
        if (BenchmarkInstrumentation.active() && future != null) {
            future.thenRun(BenchmarkInstrumentation::uploadCompleted);
        }
    }
}
