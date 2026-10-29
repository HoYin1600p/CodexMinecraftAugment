package com.hoyin1600p.cma.actor;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraftforge.network.NetworkConstants;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * The server side of an actor's connection. An embedded channel stands in for the socket, so Forge's login path and
 * disconnect handling work as for a real player, and every outbound packet is dropped because no client listens.
 * The modded network version marks it as a Forge connection; the loopback address keeps mods that parse a player's
 * IP address (Vault Hunters treats unparseable ones as fake players) working.
 */
final class ActorConnection extends Connection {
    private static final AttributeKey<String> NETWORK_VERSION = AttributeKey.valueOf("fml:netversion");
    private static final SocketAddress LOOPBACK = new InetSocketAddress(InetAddress.getLoopbackAddress(), 25565);

    ActorConnection() {
        super(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(this);
        channel.attr(NETWORK_VERSION).set(NetworkConstants.NETVERSION);
    }

    @Override
    public void send(Packet<?> packet) {
    }

    /** Completes the listener at once: vanilla kicks close the connection from the disconnect packet's listener. */
    @Override
    @SuppressWarnings("unchecked")
    public void send(Packet<?> packet, GenericFutureListener<? extends Future<? super Void>> listener) {
        if (listener == null) {
            return;
        }
        try {
            ((GenericFutureListener<Future<? super Void>>) listener).operationComplete(channel().newSucceededFuture());
        } catch (Exception exception) {
            throw new IllegalStateException("actor packet listener failed", exception);
        }
    }

    @Override
    public SocketAddress getRemoteAddress() {
        return LOOPBACK;
    }
}
