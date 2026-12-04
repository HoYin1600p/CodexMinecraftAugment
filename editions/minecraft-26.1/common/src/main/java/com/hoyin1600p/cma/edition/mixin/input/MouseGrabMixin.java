package com.hoyin1600p.cma.edition.mixin.input;

import com.hoyin1600p.cma.control.MouseGrabPolicy;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Suppresses native OS mouse grab while CMA mouse-grab suppression is active. */
@Mixin(MouseHandler.class)
public abstract class MouseGrabMixin {
    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private void cma$suppressNativeGrab(CallbackInfo callback) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean focused = minecraft != null && minecraft.isWindowActive();
        if (MouseGrabPolicy.shouldSuppress(focused, false)) {
            callback.cancel();
        }
    }
}
