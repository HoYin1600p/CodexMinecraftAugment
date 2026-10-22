package com.hoyin1600p.cma.edition.forge.mixin;

import com.hoyin1600p.cma.edition.forge.CmaForgeClient;
import net.minecraft.client.multiplayer.chat.ChatListener;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Forge posts no event for action-bar text: {@code handleOverlay} bypasses {@code ForgeHooksClient.onClientSystemMessage}.
 * This hook forwards it to the core, as NeoForge's system chat event does for overlays.
 */
@Mixin(ChatListener.class)
public abstract class ChatListenerOverlayMixin {
    @Inject(method = "handleOverlay", at = @At("HEAD"))
    private void cma$forwardOverlay(Component message, CallbackInfo callback) {
        CmaForgeClient.onOverlayMessage(message);
    }
}
