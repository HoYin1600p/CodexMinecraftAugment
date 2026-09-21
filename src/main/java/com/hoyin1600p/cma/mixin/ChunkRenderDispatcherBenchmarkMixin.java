package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

@Mixin(ChunkRenderDispatcher.class)
abstract class ChunkRenderDispatcherBenchmarkMixin {
    @Inject(method = "schedule", at = @At("HEAD"), require = 0)
    private void cma$benchmarkMeshScheduled(CallbackInfo callback) {
        BenchmarkInstrumentation.meshScheduled();
    }

    @Inject(method = "uploadChunkLayer", at = @At("HEAD"), require = 0)
    private void cma$benchmarkUploadQueued(CallbackInfoReturnable<CompletableFuture<Void>> callback) {
        BenchmarkInstrumentation.uploadQueued();
    }

    @Inject(method = "uploadChunkLayer", at = @At("RETURN"), require = 0)
    private void cma$benchmarkUploadCompletion(CallbackInfoReturnable<CompletableFuture<Void>> callback) {
        CompletableFuture<Void> future = callback.getReturnValue();
        if (BenchmarkInstrumentation.active() && future != null) {
            future.thenRun(BenchmarkInstrumentation::uploadCompleted);
        }
    }
}
