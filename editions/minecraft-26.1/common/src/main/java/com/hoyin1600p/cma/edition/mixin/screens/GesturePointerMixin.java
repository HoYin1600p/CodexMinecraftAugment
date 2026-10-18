package com.hoyin1600p.cma.edition.mixin.screens;

import com.hoyin1600p.cma.edition.screens.GesturePointer;
import com.hoyin1600p.cma.edition.screens.GuiGesture;
import com.hoyin1600p.cma.edition.control.PointerOverride;
import com.hoyin1600p.cma.edition.client.ClientCompat;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MouseHandler.class)
public abstract class GesturePointerMixin {
    @Inject(method = "getScaledXPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$gestureX(Window window, CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point == null) point = PointerOverride.point(ClientCompat.screen(Minecraft.getInstance()));
        if (point != null) callback.setReturnValue(point.x());
    }

    @Inject(method = "getScaledYPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$gestureY(Window window, CallbackInfoReturnable<Double> callback) {
        GuiGesture.Point point = GesturePointer.point();
        if (point == null) point = PointerOverride.point(ClientCompat.screen(Minecraft.getInstance()));
        if (point != null) callback.setReturnValue(point.y());
    }
}
