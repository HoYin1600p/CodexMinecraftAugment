package com.hoyin1600p.cma.edition.mixin.client;

import com.hoyin1600p.cma.edition.diagnostic.DiagnosticsService;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftDiagnosticsMixin {
    @Inject(method = "runTick", at = @At("TAIL"))
    private void cma$captureRequestedDiagnostics(boolean renderLevel, CallbackInfo callback) {
        DiagnosticsService.INSTANCE.frameRendered();
    }
}
