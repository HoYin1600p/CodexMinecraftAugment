package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.class)
abstract class SectionRenderDispatcherUploadMixin {
    @Inject(method = "uploadGlobalGeomBuffersToGPU()V", at = @At("HEAD"), require = 0)
    private void cma$benchmarkUploadQueued(CallbackInfo callback) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.uploadQueued();
        }
    }

    @Inject(method = "uploadGlobalGeomBuffersToGPU()V", at = @At("RETURN"), require = 0)
    private void cma$benchmarkUploadCompleted(CallbackInfo callback) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.uploadCompleted();
        }
    }
}
