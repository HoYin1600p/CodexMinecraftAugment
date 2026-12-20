package com.hoyin1600p.cma.mixin;

import com.hoyin1600p.cma.CodexMinecraftAugment;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Release controls and close the bridge and lifecycle writers before Minecraft begins teardown. */
@Mixin(Minecraft.class)
public abstract class MinecraftLifecycleMixin {
    @Inject(method = "destroy", at = @At("HEAD"), require = 0)
    private void cma$onClientStopping(CallbackInfo callback) {
        CodexMinecraftAugment.onClientStopping((Minecraft) (Object) this);
    }
}
