package com.hoyin1600p.cma.edition.mixin.input;

import net.minecraft.client.MouseHandler;
import com.hoyin1600p.cma.edition.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(MouseHandler.class)
public interface MouseInput {
    @Invoker("onPress") void cma$button(long window, int button, int action, int modifiers);
    @Invoker("onScroll") void cma$scroll(long window, double horizontal, double vertical);
}
