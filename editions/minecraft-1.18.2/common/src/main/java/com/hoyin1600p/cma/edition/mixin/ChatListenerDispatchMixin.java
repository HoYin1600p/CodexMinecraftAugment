package com.hoyin1600p.cma.edition.mixin;

import com.hoyin1600p.cma.edition.control.DisplayedTextCapture;
import com.hoyin1600p.cma.edition.control.PacketChatCapture;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundChatPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ChatListenerDispatchMixin {
    @Inject(method = "handleChat", at = @At("HEAD"))
    private void cma$begin(ClientboundChatPacket packet, CallbackInfo callback) {
        // Vanilla can re-enter this handler after moving the packet to the client thread.
        if (!net.minecraft.client.Minecraft.getInstance().isSameThread()) return;
        DisplayedTextCapture.beginChatListenerDispatch();
        PacketChatCapture.record(packet);
    }
    @Inject(method = "handleChat", at = @At("RETURN"))
    private void cma$end(ClientboundChatPacket packet, CallbackInfo callback) {
        if (net.minecraft.client.Minecraft.getInstance().isSameThread()) DisplayedTextCapture.endChatListenerDispatch();
    }
}
