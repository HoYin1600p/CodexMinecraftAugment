package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherBenchmarkMixin {
    @Inject(
            method = "render(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkEntityStart(
            EntityRenderState state, double x, double y, double z, PoseStack pose,
            MultiBufferSource buffers, int packedLight, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.entityStart();
    }

    @Inject(
            method = "render(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkEntityEnd(
            EntityRenderState state, double x, double y, double z, PoseStack pose,
            MultiBufferSource buffers, int packedLight, CallbackInfo callback
    ) {
        BenchmarkInstrumentation.entityEnd();
    }
}
