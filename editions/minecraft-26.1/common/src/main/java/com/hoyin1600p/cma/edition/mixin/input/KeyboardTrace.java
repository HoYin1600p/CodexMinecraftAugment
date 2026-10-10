package com.hoyin1600p.cma.edition.mixin.input;

import com.hoyin1600p.cma.edition.input.InputTrace;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public abstract class KeyboardTrace {
    @Inject(method = "keyPress", at = @At("HEAD"))
    private void cma$trace(long window, int action, KeyEvent event, CallbackInfo callback) {
        InputTrace.record(event, action, "handler_head");
    }

    @Inject(method = "keyPress", at = @At("RETURN"))
    private void cma$traceReturn(long window, int action, KeyEvent event, CallbackInfo callback) {
        InputTrace.record(event, action, "handler_return");
    }
}
