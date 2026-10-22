package com.hoyin1600p.cma.edition.mixin;

import com.hoyin1600p.cma.edition.control.DisplayedTextCapture;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
public abstract class OverlayMessageCaptureMixin {
    @Inject(method = "setOverlayMessage", at = @At("HEAD"))
    private void cma$recordOverlayMessage(Component message, boolean animateColor, CallbackInfo callback) {
        DisplayedTextCapture.recordOverlay(message);
    }
}
