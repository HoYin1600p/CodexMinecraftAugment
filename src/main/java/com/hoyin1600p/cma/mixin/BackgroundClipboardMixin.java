package com.hoyin1600p.cma.mixin;
import com.hoyin1600p.cma.control.BackgroundInput;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(KeyboardHandler.class)
public abstract class BackgroundClipboardMixin {
    @Inject(method="getClipboard",at=@At("HEAD"),cancellable=true)
    private void cma$privateClipboard(CallbackInfoReturnable<String> result) {
        if (BackgroundInput.isolated() && BackgroundInput.onGameThread()) result.setReturnValue("");
    }
    @Inject(method="setClipboard",at=@At("HEAD"),cancellable=true)
    private void cma$noHostClipboard(String value, CallbackInfo result) {
        if (BackgroundInput.isolated() && BackgroundInput.onGameThread()) result.cancel();
    }
}
