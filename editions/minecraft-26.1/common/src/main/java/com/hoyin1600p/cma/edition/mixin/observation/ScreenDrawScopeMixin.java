package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks the span in which the open screen draws, so {@code screen.inspect includeText} keeps the screen's own text and
 * items and not the in-game HUD beneath it. Observation only.
 */
@Mixin(Screen.class)
public abstract class ScreenDrawScopeMixin {
    @Inject(method = "extractRenderStateWithTooltipAndSubtitles(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
            at = @At("HEAD"))
    private void cma$screenDrawStart(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta,
                                     CallbackInfo callback) {
        RenderedTextLog.screenStart();
    }

    @Inject(method = "extractRenderStateWithTooltipAndSubtitles(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
            at = @At("RETURN"))
    private void cma$screenDrawEnd(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta,
                                   CallbackInfo callback) {
        RenderedTextLog.screenEnd();
    }
}
