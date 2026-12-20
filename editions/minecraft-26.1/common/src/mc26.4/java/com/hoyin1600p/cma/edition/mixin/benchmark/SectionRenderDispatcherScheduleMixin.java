package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.class)
abstract class SectionRenderDispatcherScheduleMixin {
    @Inject(
            method = "schedule(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection$SectionTask;)V",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkMeshScheduled(
            SectionRenderDispatcher.RenderSection.SectionTask task, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.meshScheduled();
    }
}
