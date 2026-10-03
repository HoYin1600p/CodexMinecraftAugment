package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import net.minecraft.client.gui.Gui;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
abstract class GuiOverlayCaptureMixin {
    @Inject(method = "setOverlayMessage", at = @At("HEAD"))
    private void cma$recordActionBar(Component message, boolean animateColor, CallbackInfo callback) {
        CodexMinecraftAugment.clientState().recordDisplayed(message, "ACTION_BAR");
    }
}
