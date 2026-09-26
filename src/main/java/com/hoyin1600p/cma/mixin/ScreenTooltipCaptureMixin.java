package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.observation.RenderedTextRecorder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Every Screen tooltip path renders through renderTooltipInternal; tag the text drawn inside it. */
@Mixin(Screen.class)
abstract class ScreenTooltipCaptureMixin {
    @Inject(method = "renderTooltipInternal", at = @At("HEAD"), require = 0)
    private void cma$tooltipStart(PoseStack poseStack, List<ClientTooltipComponent> components, int x, int y,
                                  CallbackInfo callback) {
        RenderedTextRecorder.tooltipStart();
    }

    @Inject(method = "renderTooltipInternal", at = @At("RETURN"), require = 0)
    private void cma$tooltipEnd(PoseStack poseStack, List<ClientTooltipComponent> components, int x, int y,
                                CallbackInfo callback) {
        RenderedTextRecorder.tooltipEnd();
    }
}
