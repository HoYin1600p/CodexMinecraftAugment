package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.GesturePointer;
import com.hoyin1600p.cma.edition.screens.GuiGesture;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Screen rendering reads getScaledXPos/getScaledYPos; mod code (for example a radial menu picking on key.raw release)
 * may read the window-space xpos()/ypos() instead, so both report the held GUI point.
 */
@Mixin(MouseHandler.class)
public abstract class GesturePointerMixin {
    @Inject(method = "getScaledXPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$gestureScaledX(Window window, CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point != null) callback.setReturnValue(point.x());
    }

    @Inject(method = "getScaledYPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$gestureScaledY(Window window, CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point != null) callback.setReturnValue(point.y());
    }

    @Inject(method = "xpos", at = @At("HEAD"), cancellable = true)
    private void cma$gestureX(CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point == null) return;
        Window window = Minecraft.getInstance().getWindow();
        int guiWidth = window.getGuiScaledWidth();
        if (guiWidth > 0) callback.setReturnValue(point.x() * window.getScreenWidth() / guiWidth);
    }

    @Inject(method = "ypos", at = @At("HEAD"), cancellable = true)
    private void cma$gestureY(CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point == null) return;
        Window window = Minecraft.getInstance().getWindow();
        int guiHeight = window.getGuiScaledHeight();
        if (guiHeight > 0) callback.setReturnValue(point.y() * window.getScreenHeight() / guiHeight);
    }
}
