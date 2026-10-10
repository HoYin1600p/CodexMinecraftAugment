package com.hoyin1600p.cma.edition.mixin.input;

import net.minecraft.client.KeyboardHandler;
import com.hoyin1600p.cma.edition.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(KeyboardHandler.class)
public interface KeyboardInput {
    @Invoker("keyPress") void cma$keyPress(long window, int key, int scanCode, int action, int modifiers);
}
