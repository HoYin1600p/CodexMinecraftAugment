package com.hoyin1600p.cma.edition.mixin.input;

import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(MouseHandler.class)
public interface MouseInput {
    @Invoker("onButton") void cma$button(long window, MouseButtonInfo button, int action);
    @Invoker("onScroll") void cma$scroll(long window, double horizontal, double vertical);
}
