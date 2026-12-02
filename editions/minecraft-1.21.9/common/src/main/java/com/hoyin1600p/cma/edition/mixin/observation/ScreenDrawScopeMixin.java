package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Marks the span in which the open screen draws in 1.21.9. Observation only. */
@Mixin(Screen.class)
public abstract class ScreenDrawScopeMixin {
    @Inject(method = "renderWithTooltipAndSubtitles(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("HEAD"))
    private void cma$screenDrawStart(GuiGraphics graphics, int mouseX, int mouseY, float delta, CallbackInfo callback) {
        RenderedTextLog.screenStart();
    }

    @Inject(method = "renderWithTooltipAndSubtitles(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("RETURN"))
    private void cma$screenDrawEnd(GuiGraphics graphics, int mouseX, int mouseY, float delta, CallbackInfo callback) {
        RenderedTextLog.screenEnd();
    }
}
