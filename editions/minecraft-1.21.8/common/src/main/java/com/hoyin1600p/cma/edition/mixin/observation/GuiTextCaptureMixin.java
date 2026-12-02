package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.RenderedTextHooks;
import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.gui.render.state.GuiRenderState;
import net.minecraft.client.gui.render.state.GuiTextRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Captures submitted GUI text states in Minecraft 1.21.6+ (HEAD-only observation). */
@Mixin(GuiRenderState.class)
public abstract class GuiTextCaptureMixin {
    @Inject(method = "submitText(Lnet/minecraft/client/gui/render/state/GuiTextRenderState;)V", at = @At("HEAD"))
    private void cma$captureText(GuiTextRenderState state, CallbackInfo callback) {
        if (RenderedTextLog.recording() && state != null) {
            RenderedTextHooks.text(state.text, state.x, state.y, state.color, state.pose);
        }
    }
}
