package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatComponent.class)
abstract class ChatDisplayCaptureMixin {
    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;)V", at = @At("HEAD"))
    private void cma$recordDisplayedChat(Component message, CallbackInfo callback) {
        CodexMinecraftAugment.clientState().recordDisplayed(message, "CLIENT");
    }
}
