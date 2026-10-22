package com.hoyin1600p.cma.edition.mixin.input;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(KeyboardHandler.class)
public interface KeyboardInput {
    @Invoker("keyPress") void cma$keyPress(long window, int action, KeyEvent event);
}
