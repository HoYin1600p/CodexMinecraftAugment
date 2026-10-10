package com.hoyin1600p.cma.edition.mixin.observation;

import com.hoyin1600p.cma.edition.observation.SyntheticModifiers;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class MinecraftObservationInputMixin {
    @Inject(method = "hasShiftDown", at = @At("HEAD"), cancellable = true)
    private void cma$observeShift(CallbackInfoReturnable<Boolean> callback) {
        Integer mask = SyntheticModifiers.modifiers();
        if (mask != null) callback.setReturnValue((mask & 1) != 0);
    }

    @Inject(method = "hasControlDown", at = @At("HEAD"), cancellable = true)
    private void cma$observeControl(CallbackInfoReturnable<Boolean> callback) {
        Integer mask = SyntheticModifiers.modifiers();
        if (mask != null) callback.setReturnValue((mask & 2) != 0);
    }

    @Inject(method = "hasAltDown", at = @At("HEAD"), cancellable = true)
    private void cma$observeAlt(CallbackInfoReturnable<Boolean> callback) {
        Integer mask = SyntheticModifiers.modifiers();
        if (mask != null) callback.setReturnValue((mask & 4) != 0);
    }
}
