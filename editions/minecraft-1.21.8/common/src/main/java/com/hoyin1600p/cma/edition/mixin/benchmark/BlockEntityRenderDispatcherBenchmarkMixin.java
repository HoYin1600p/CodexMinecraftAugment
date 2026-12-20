package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockEntityRenderDispatcher.class)
abstract class BlockEntityRenderDispatcherBenchmarkMixin {
    @Inject(method = "render", at = @At("HEAD"), require = 0)
    private void cma$benchmarkBlockEntityStart(
            BlockEntity blockEntity, float partialTick, PoseStack pose, MultiBufferSource buffers,
            CallbackInfo callback
    ) {
        BenchmarkInstrumentation.blockEntityStart();
    }

    @Inject(method = "render", at = @At("RETURN"), require = 0)
    private void cma$benchmarkBlockEntityEnd(
            BlockEntity blockEntity, float partialTick, PoseStack pose, MultiBufferSource buffers,
            CallbackInfo callback
    ) {
        BenchmarkInstrumentation.blockEntityEnd();
    }
}
