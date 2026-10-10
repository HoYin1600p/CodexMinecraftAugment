package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.control.BackgroundInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Vanilla keeps attacking a block (mining) only while the native mouse is grabbed. A background client has no grab: the window
 * is not focused (vanilla grabs only an active window) or CMA suppresses the grab while it owns input (BackgroundMouseMixin). An
 * attack key that is down then comes from CMA, since an unfocused window receives no physical input, so it keeps mining.
 */
@Mixin(Minecraft.class)
abstract class BackgroundAttackMixin {
    @Redirect(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MouseHandler;isMouseGrabbed()Z"))
    private boolean cma$continueAttackWithoutNativeGrab(MouseHandler mouseHandler) {
        return mouseHandler.isMouseGrabbed() || BackgroundInput.isolated() || !((Minecraft) (Object) this).isWindowActive();
    }
}
