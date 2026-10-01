package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Window-source observations read the back buffer here: after every overlay drew onto it, before the swap. */
@Mixin(Minecraft.class)
abstract class MinecraftWindowCaptureMixin {
    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay()V"))
    private void cma$captureWindowBeforeSwap(boolean renderLevel, CallbackInfo callback) {
        CodexMinecraftAugment.observations().beforeBufferSwap((Minecraft) (Object) this);
    }
}
