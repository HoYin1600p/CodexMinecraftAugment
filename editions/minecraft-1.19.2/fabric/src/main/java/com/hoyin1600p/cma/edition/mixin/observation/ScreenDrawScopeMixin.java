package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks the span in which the open screen draws, so {@code screen.inspect includeText} keeps the screen's own text and
 * items and not the in-game HUD beneath it. Minecraft 1.19.2 has no render wrapper on Screen; Fabric invokes
 * {@code Screen.render} directly from {@code GameRenderer.render}. Observation only.
 */
@Mixin(GameRenderer.class)
public abstract class ScreenDrawScopeMixin {
    private static final String SCREEN_RENDER =
            "Lnet/minecraft/client/gui/screens/Screen;render(Lcom/mojang/blaze3d/vertex/PoseStack;IIF)V";

    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE", target = SCREEN_RENDER))
    private void cma$screenDrawStart(float delta, long nanoTime, boolean renderLevel, CallbackInfo callback) {
        RenderedTextLog.screenStart();
    }

    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE", target = SCREEN_RENDER, shift = At.Shift.AFTER))
    private void cma$screenDrawEnd(float delta, long nanoTime, boolean renderLevel, CallbackInfo callback) {
        RenderedTextLog.screenEnd();
    }
}