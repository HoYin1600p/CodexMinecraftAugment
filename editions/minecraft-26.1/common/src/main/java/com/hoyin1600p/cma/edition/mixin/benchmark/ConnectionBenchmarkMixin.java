package com.hoyin1600p.cma.edition.mixin.benchmark;

import com.hoyin1600p.cma.benchmark.BenchmarkInstrumentation;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
abstract class ConnectionBenchmarkMixin {
    @Inject(
            method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkInbound(ChannelHandlerContext context, Packet<?> packet, CallbackInfo callback) {
        BenchmarkInstrumentation.packetInbound();
    }

    @Inject(
            method = "send(Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD"),
            require = 0
    )
    private void cma$benchmarkOutbound(Packet<?> packet, CallbackInfo callback) {
        BenchmarkInstrumentation.packetOutbound();
    }
}
