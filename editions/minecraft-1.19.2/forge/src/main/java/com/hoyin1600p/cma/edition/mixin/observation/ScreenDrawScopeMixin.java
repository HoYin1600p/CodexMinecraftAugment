package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.observation.RenderedTextLog;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks the span in which the open screen draws, so {@code screen.inspect includeText} keeps the screen's own text and
 * items and not the in-game HUD beneath it. Forge 1.19.2 routes screen rendering through
 * {@code ForgeHooksClient.drawScreen}. Observation only.
 */
@Mixin(GameRenderer.class)
public abstract class ScreenDrawScopeMixin {
    private static final String FORGE_DRAW_SCREEN =
            "Lnet/minecraftforge/client/ForgeHooksClient;drawScreen(Lnet/minecraft/client/gui/screens/Screen;Lcom/mojang/blaze3d/vertex/PoseStack;IIF)V";

    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE", target = FORGE_DRAW_SCREEN, remap = false))
    private void cma$screenDrawStart(float delta, long nanoTime, boolean renderLevel, CallbackInfo callback) {
        RenderedTextLog.screenStart();
    }

    @Inject(method = "render(FJZ)V", at = @At(value = "INVOKE", target = FORGE_DRAW_SCREEN, remap = false, shift = At.Shift.AFTER))
    private void cma$screenDrawEnd(float delta, long nanoTime, boolean renderLevel, CallbackInfo callback) {
        RenderedTextLog.screenEnd();
    }
}