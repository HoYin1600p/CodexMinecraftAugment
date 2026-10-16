package com.hoyin1600p.cma.edition.mixin;

import com.hoyin1600p.cma.edition.client.ClientCompat;
import com.hoyin1600p.cma.edition.control.PointerOverride;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** While ui.hover holds a GUI cursor for the open screen, screen rendering reads that position instead of the OS pointer. */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerPointerOverrideMixin {
    @Inject(method = "getScaledXPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$heldGuiX(Window window, CallbackInfoReturnable<Double> callback) {
        if (PointerOverride.isHeldFor(ClientCompat.screen(Minecraft.getInstance()))) {
            callback.setReturnValue(PointerOverride.guiX());
        }
    }

    @Inject(method = "getScaledYPos(Lcom/mojang/blaze3d/platform/Window;)D", at = @At("HEAD"), cancellable = true)
    private void cma$heldGuiY(Window window, CallbackInfoReturnable<Double> callback) {
        if (PointerOverride.isHeldFor(ClientCompat.screen(Minecraft.getInstance()))) {
            callback.setReturnValue(PointerOverride.guiY());
        }
    }
}
