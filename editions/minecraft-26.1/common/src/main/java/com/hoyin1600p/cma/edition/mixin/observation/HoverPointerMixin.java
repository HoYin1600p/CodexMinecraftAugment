package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.SyntheticModifiers;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The 26.x screen renderer reads the pointer through getScaledXPos/getScaledYPos, which use the raw fields and skip the
 * xpos()/ypos() overrides of {@link MouseObservationInputMixin}; without this the held hover of observe.hover_capture
 * never reaches the rendered screen and no tooltip is drawn.
 */
@Mixin(MouseHandler.class)
public abstract class HoverPointerMixin {
    @Inject(method = "getScaledXPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$hoverScaledX(Window window, CallbackInfoReturnable<Double> callback) {
        Double x = SyntheticModifiers.windowX();
        if (x != null) callback.setReturnValue(x * window.getGuiScaledWidth() / window.getScreenWidth());
    }

    @Inject(method = "getScaledYPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$hoverScaledY(Window window, CallbackInfoReturnable<Double> callback) {
        Double y = SyntheticModifiers.windowY();
        if (y != null) callback.setReturnValue(y * window.getGuiScaledHeight() / window.getScreenHeight());
    }
}
