package com.hoyin1600p.cma.edition.mixin;

import com.hoyin1600p.cma.edition.control.DisplayedTextCapture;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatComponent.class)
public abstract class ChatComponentDisplayCaptureMixin {
    @Inject(method = {"addClientSystemMessage", "addServerSystemMessage"}, at = @At("HEAD"))
    private void cma$recordDirectChatLine(Component message, CallbackInfo callback) {
        DisplayedTextCapture.recordChatLine(message);
    }
}
