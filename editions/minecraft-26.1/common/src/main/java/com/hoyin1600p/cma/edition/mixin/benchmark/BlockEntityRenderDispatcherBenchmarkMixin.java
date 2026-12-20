package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Measures {@code BlockEntityRenderDispatcher.submit} command-submission time only; deferred GPU/feature draw
 * execution runs separately inside the render-pass frame timing.
 */
@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityRenderDispatcherBenchmarkMixin {
    @Inject(method = "submit", at = @At("HEAD"), require = 0)
    private void cma$benchmarkBlockEntityStart(
            BlockEntityRenderState state, PoseStack pose, SubmitNodeCollector collector,
            CameraRenderState camera, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.blockEntityStart();
    }

    @Inject(method = "submit", at = @At("RETURN"), require = 0)
    private void cma$benchmarkBlockEntityEnd(
            BlockEntityRenderState state, PoseStack pose, SubmitNodeCollector collector,
            CameraRenderState camera, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.blockEntityEnd();
    }
}
