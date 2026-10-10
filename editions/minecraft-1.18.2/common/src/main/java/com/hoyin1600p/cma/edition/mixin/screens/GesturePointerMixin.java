package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.GesturePointer;
import com.hoyin1600p.cma.edition.screens.GuiGesture;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MouseHandler.class)
public abstract class GesturePointerMixin {
    @Inject(method = "xpos", at = @At("HEAD"), cancellable = true)
    private void cma$gestureX(CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point != null) callback.setReturnValue(point.x() * net.minecraft.client.Minecraft.getInstance().getWindow().getScreenWidth() / net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScaledWidth());
    }

    @Inject(method = "ypos", at = @At("HEAD"), cancellable = true)
    private void cma$gestureY(CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point != null) callback.setReturnValue(point.y() * net.minecraft.client.Minecraft.getInstance().getWindow().getScreenHeight() / net.minecraft.client.Minecraft.getInstance().getWindow().getGuiScaledHeight());
    }
}
