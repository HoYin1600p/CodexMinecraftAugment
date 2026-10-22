package com.hoyin1600p.cma.edition.mixin.input;

import com.hoyin1600p.cma.edition.input.OwnedInput;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Minecraft 26.3 polls keys without a window argument (SDL keyboard state), keyed by scancode. */
@Mixin(InputConstants.class)
public abstract class VirtualKeys {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private static void cma$held(int key, CallbackInfoReturnable<Boolean> callback) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && OwnedInput.keyDown(minecraft.getWindow().handle(), key)) callback.setReturnValue(true);
    }
}
