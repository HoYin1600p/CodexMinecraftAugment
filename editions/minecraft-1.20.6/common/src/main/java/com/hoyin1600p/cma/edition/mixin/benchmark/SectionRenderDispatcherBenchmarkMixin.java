package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRenderDispatcher.class)
abstract class SectionRenderDispatcherBenchmarkMixin {
    @Inject(method = "schedule", at = @At("HEAD"), require = 0)
    private void cma$benchmarkMeshScheduled(CallbackInfo callback) {
        BenchmarkInstrumentation.meshScheduled();
    }

    @Inject(method = "uploadSectionLayer", at = @At("HEAD"), require = 0)
    private void cma$benchmarkUploadQueued(CallbackInfoReturnable<CompletableFuture<Void>> callback) {
        BenchmarkInstrumentation.uploadQueued();
    }

    @Inject(method = "uploadSectionLayer", at = @At("RETURN"), require = 0)
    private void cma$benchmarkUploadCompletion(CallbackInfoReturnable<CompletableFuture<Void>> callback) {
        CompletableFuture<Void> future = callback.getReturnValue();
        if (BenchmarkInstrumentation.active() && future != null) {
            future.thenRun(BenchmarkInstrumentation::uploadCompleted);
        }
    }
}
