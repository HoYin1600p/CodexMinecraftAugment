package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.control.CommandDispatch;
import com.hoyin1600p.cma.control.ServerCommandPacing;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
abstract class LocalPlayerChatMixin {
    @Inject(method = "chat", at = @At("HEAD"))
    private void cma$recordOutgoingChat(String message, CallbackInfo callback) {
        CommandDispatch.recordOutgoingChat();
        if (message.startsWith("/")) {
            ServerCommandPacing.recordSent(System.nanoTime());
        }
    }
}
