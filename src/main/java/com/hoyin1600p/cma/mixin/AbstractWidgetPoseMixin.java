package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.observation.WidgetPoses;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.components.AbstractWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractWidget.class)
public abstract class AbstractWidgetPoseMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void cma$recordPose(PoseStack poseStack, int mouseX, int mouseY, float partialTick, CallbackInfo ci) {
        WidgetPoses.record(this, poseStack.last().pose());
    }
}
