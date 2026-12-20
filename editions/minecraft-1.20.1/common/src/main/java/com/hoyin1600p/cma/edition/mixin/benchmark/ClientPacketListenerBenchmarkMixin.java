package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerBenchmarkMixin {
    @Inject(method = "handleLevelChunkWithLight", at = @At("HEAD"), require = 0)
    private void cma$benchmarkChunkStart(ClientboundLevelChunkWithLightPacket packet, CallbackInfo callback) {
        BenchmarkInstrumentation.chunkPacketStart();
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("RETURN"), require = 0)
    private void cma$benchmarkChunkEnd(ClientboundLevelChunkWithLightPacket packet, CallbackInfo callback) {
        BenchmarkInstrumentation.chunkPacketEnd();
    }

    @Inject(method = "handleForgetLevelChunk", at = @At("RETURN"), require = 0)
    private void cma$benchmarkChunkForgotten(ClientboundForgetLevelChunkPacket packet, CallbackInfo callback) {
        BenchmarkInstrumentation.chunkForgotten();
    }

    @Inject(method = "handleLightUpdatePacket", at = @At("RETURN"), require = 0)
    private void cma$benchmarkLight(ClientboundLightUpdatePacket packet, CallbackInfo callback) {
        BenchmarkInstrumentation.lightUpdated();
    }
}
