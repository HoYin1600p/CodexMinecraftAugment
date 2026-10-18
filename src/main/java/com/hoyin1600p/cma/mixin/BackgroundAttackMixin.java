package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.control.BackgroundInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Continue CMA-owned mining without grabbing the native cursor. Unfocused windows can retain a physical
 * key state, so lack of focus alone must never bypass vanilla's mouse-grab check.
 */
@Mixin(Minecraft.class)
abstract class BackgroundAttackMixin {
    @Redirect(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MouseHandler;isMouseGrabbed()Z"))
    private boolean cma$continueAttackWithoutNativeGrab(MouseHandler mouseHandler) {
        return mouseHandler.isMouseGrabbed() || BackgroundInput.holdsAttack();
    }
}
