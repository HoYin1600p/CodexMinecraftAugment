package com.hoyin1600p.cma.mixin;
import com.hoyin1600p.cma.control.BackgroundInput;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public abstract class BackgroundKeyboardMixin {
    @Inject(method="keyPress",at=@At("HEAD"),cancellable=true)
    private void cma$physicalKey(long window,int key,int scan,int action,int modifiers,CallbackInfo ci) {
        if (BackgroundInput.suppressPhysical()) {
            if (action==1) BackgroundInput.takeover();
            ci.cancel();
        }
    }
    @Inject(method="charTyped",at=@At("HEAD"),cancellable=true)
    private void cma$physicalCharacter(long window,int codepoint,int modifiers,CallbackInfo ci) {
        if (BackgroundInput.suppressPhysical()) { BackgroundInput.takeover(); ci.cancel(); }
    }
}
