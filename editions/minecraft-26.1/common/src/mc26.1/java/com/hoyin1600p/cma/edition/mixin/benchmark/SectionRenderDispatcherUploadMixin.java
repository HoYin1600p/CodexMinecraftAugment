package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;

@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class SectionRenderDispatcherUploadMixin {
    @Inject(
            method = "addSectionBuffersToUberBuffer(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;)Z",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkUploadQueued(
            ChunkSectionLayer layer, CompiledSectionMesh mesh, ByteBuffer vertexBuffer, ByteBuffer indexBuffer,
            CallbackInfoReturnable<Boolean> callback
    ) {
        if (BenchmarkInstrumentation.active()
                && vertexBuffer != null
                && mesh != null
                && mesh.getSectionDraw(layer) != null
                && Boolean.TRUE.equals(callback.getReturnValue())) {
            BenchmarkInstrumentation.uploadQueued();
        }
    }

    @Inject(
            method = "vertexBufferUploadCallback(Lnet/minecraft/client/renderer/chunk/SectionMesh;Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)V",
            at = @At("RETURN"),
            require = 0
    )
    private void cma$benchmarkUploadCompleted(SectionMesh mesh, ChunkSectionLayer layer, CallbackInfo callback) {
        if (BenchmarkInstrumentation.active()) {
            BenchmarkInstrumentation.uploadCompleted();
        }
    }
}
