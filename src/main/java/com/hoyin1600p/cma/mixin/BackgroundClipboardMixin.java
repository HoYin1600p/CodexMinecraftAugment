package com.hoyin1600p.cma.mixin;
import com.hoyin1600p.cma.control.BackgroundInput;
import com.hoyin1600p.cma.control.PrivateClipboard;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.*;
/** While CMA owns input, or after clipboard.set until the bridge disarms, the game sees a private clipboard (clipboard.set / clipboard.get), never the host's. */
@Mixin(KeyboardHandler.class)
public abstract class BackgroundClipboardMixin {
    @Inject(method="getClipboard",at=@At("HEAD"),cancellable=true)
    private void cma$privateClipboard(CallbackInfoReturnable<String> result) {
        if (PrivateClipboard.active() && BackgroundInput.onGameThread()) result.setReturnValue(PrivateClipboard.text());
    }
    @Inject(method="setClipboard",at=@At("HEAD"),cancellable=true)
    private void cma$noHostClipboard(String value, CallbackInfo result) {
        if (PrivateClipboard.active() && BackgroundInput.onGameThread()) {
            PrivateClipboard.storeFromGame(value);
            result.cancel();
        }
    }
}
