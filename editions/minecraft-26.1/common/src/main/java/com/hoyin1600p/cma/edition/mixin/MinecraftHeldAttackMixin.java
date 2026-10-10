package com.hoyin1600p.cma.edition.mixin;

import com.hoyin1600p.cma.edition.control.HeldKeys;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Vanilla only continues a held attack while the OS cursor is grabbed, which an unfocused test client never is.
 * While CMA itself holds key.attack, the continuation check counts the mouse as grabbed; the cursor is not touched.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftHeldAttackMixin {
    @Redirect(
            method = "handleKeybinds",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/MouseHandler;isMouseGrabbed()Z")
    )
    private boolean cma$countCmaHeldAttackAsGrabbed(MouseHandler mouseHandler) {
        return mouseHandler.isMouseGrabbed() || HeldKeys.isAttackHeldByCma();
    }
}
