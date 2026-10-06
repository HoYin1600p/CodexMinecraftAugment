package com.hoyin1600p.cma.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(MouseHandler.class)
public interface MouseHandlerInvoker {
    @Invoker("onScroll")
    void cma$invokeScroll(long window, double horizontal, double vertical);

    @Invoker("onPress")
    void cma$invokePress(long window, int button, int action, int modifiers);
}
