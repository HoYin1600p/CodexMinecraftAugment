package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.RenderedTextHooks;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every GUI string of Minecraft 26.x reaches the renderer through {@code GuiRenderState.addText}: the
 * {@code GuiGraphicsExtractor.text} overloads, widget text collectors and map labels all submit a GuiTextRenderState
 * here. HEAD-only observation; nothing is changed.
 */
@Mixin(GuiRenderState.class)
public abstract class GuiTextCaptureMixin {
    @Inject(method = "addText(Lnet/minecraft/client/renderer/state/gui/GuiTextRenderState;)V", at = @At("HEAD"))
    private void cma$captureText(GuiTextRenderState state, CallbackInfo callback) {
        if (RenderedTextLog.recording() && state != null) {
            GuiTextRenderStateAccessor fields = (GuiTextRenderStateAccessor) (Object) state;
            RenderedTextHooks.text(fields.cma$text(), fields.cma$x(), fields.cma$y(), fields.cma$color(), state.pose);
        }
    }
}
