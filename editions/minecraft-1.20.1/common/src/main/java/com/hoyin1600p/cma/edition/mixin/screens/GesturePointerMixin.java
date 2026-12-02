package com.hoyin1600p.cma.edition.mixin.screens;
import com.hoyin1600p.cma.edition.screens.GesturePointer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(MouseHandler.class)
public abstract class GesturePointerMixin {
    @Inject(method = "xpos", at = @At("HEAD"), cancellable = true)
    private void cma$gestureX(CallbackInfoReturnable<Double> callback) {
        var point = GesturePointer.point();
        var window = Minecraft.getInstance().getWindow();
        if (point != null) callback.setReturnValue(point.x() * window.getScreenWidth() / window.getGuiScaledWidth());
    }
    @Inject(method = "ypos", at = @At("HEAD"), cancellable = true)
    private void cma$gestureY(CallbackInfoReturnable<Double> callback) {
        var point = GesturePointer.point();
        var window = Minecraft.getInstance().getWindow();
        if (point != null) callback.setReturnValue(point.y() * window.getScreenHeight() / window.getGuiScaledHeight());
    }
}