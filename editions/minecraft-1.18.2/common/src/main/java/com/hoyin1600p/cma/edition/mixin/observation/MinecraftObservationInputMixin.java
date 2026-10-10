package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.SyntheticModifiers;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(net.minecraft.client.gui.screens.Screen.class)
public abstract class MinecraftObservationInputMixin {
    @Inject(method = "hasShiftDown", at = @At("HEAD"), cancellable = true)
    private static void cma$observeShift(CallbackInfoReturnable<Boolean> callback) {
        Integer mask = SyntheticModifiers.modifiers();
        if (mask != null) callback.setReturnValue((mask & 1) != 0);
    }

    @Inject(method = "hasControlDown", at = @At("HEAD"), cancellable = true)
    private static void cma$observeControl(CallbackInfoReturnable<Boolean> callback) {
        Integer mask = SyntheticModifiers.modifiers();
        if (mask != null) callback.setReturnValue((mask & 2) != 0);
    }

    @Inject(method = "hasAltDown", at = @At("HEAD"), cancellable = true)
    private static void cma$observeAlt(CallbackInfoReturnable<Boolean> callback) {
        Integer mask = SyntheticModifiers.modifiers();
        if (mask != null) callback.setReturnValue((mask & 4) != 0);
    }
}
