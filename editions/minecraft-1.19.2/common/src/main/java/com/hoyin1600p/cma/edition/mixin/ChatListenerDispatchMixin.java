package com.hoyin1600p.cma.edition.mixin;

import com.hoyin1600p.cma.edition.control.DisplayedTextCapture;
import com.hoyin1600p.cma.edition.control.PacketChatCapture;
import net.minecraft.client.multiplayer.chat.ChatListener;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatListener.class)
public abstract class ChatListenerDispatchMixin {
    @Inject(method = "handleSystemMessage", at = @At("HEAD"))
    private void cma$beginSystemMessage(Component message, boolean overlay, CallbackInfo callback) {
        DisplayedTextCapture.beginChatListenerDispatch();
        PacketChatCapture.recordGame(message, overlay);
    }

    @Inject(method = "handleSystemMessage", at = @At("RETURN"))
    private void cma$endSystemMessage(Component message, boolean overlay, CallbackInfo callback) {
        DisplayedTextCapture.endChatListenerDispatch();
    }

    @Inject(method = "handleChatMessage", at = @At("HEAD"))
    private void cma$beginChatMessage(PlayerChatMessage message, ChatType.Bound bound, CallbackInfo callback) {
        DisplayedTextCapture.beginChatListenerDispatch();
        if (message != null && bound != null) {
            PacketChatCapture.recordChat(bound.decorate(message.serverContent()));
        }
    }

    @Inject(method = "handleChatMessage", at = @At("RETURN"))
    private void cma$endChatMessage(PlayerChatMessage message, ChatType.Bound bound, CallbackInfo callback) {
        DisplayedTextCapture.endChatListenerDispatch();
    }
}