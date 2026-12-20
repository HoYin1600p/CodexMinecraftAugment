package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class LevelRendererReadyBenchmarkMixin {
    @Inject(
            method = "setSectionMesh(Lnet/minecraft/client/renderer/chunk/SectionMesh;)Lnet/minecraft/client/renderer/chunk/SectionMesh;",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkRenderReady(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> callback) {
        if (BenchmarkInstrumentation.active() && mesh instanceof CompiledSectionMesh) {
            BenchmarkInstrumentation.chunkRenderReady();
        }
    }
}
