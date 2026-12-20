package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererReadyBenchmarkMixin {
    @Inject(
            method = "addRecentlyCompiledSection(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)V",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkRenderReady(SectionRenderDispatcher.RenderSection section, CallbackInfo callback) {
        BenchmarkInstrumentation.chunkRenderReady();
    }
}
