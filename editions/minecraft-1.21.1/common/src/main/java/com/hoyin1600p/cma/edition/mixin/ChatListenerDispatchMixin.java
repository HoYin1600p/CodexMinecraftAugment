package com.hoyin1600p.cma.edition.mixin;

import com.hoyin1600p.cma.edition.control.DisplayedTextCapture;
import net.minecraft.client.multiplayer.chat.ChatListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatListener.class)
public abstract class ChatListenerDispatchMixin {
    @Inject(method = {"handleSystemMessage", "handlePlayerChatMessage", "handleDisguisedChatMessage"}, at = @At("HEAD"))
    private void cma$beginChatListenerDispatch(CallbackInfo callback) {
        DisplayedTextCapture.beginChatListenerDispatch();
    }

    @Inject(method = {"handleSystemMessage", "handlePlayerChatMessage", "handleDisguisedChatMessage"}, at = @At("RETURN"))
    private void cma$endChatListenerDispatch(CallbackInfo callback) {
        DisplayedTextCapture.endChatListenerDispatch();
    }
}
